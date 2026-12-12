package com.gencode.app.client.github

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.client.github.data.GhIssue
import com.gencode.app.client.github.data.GhPull
import com.gencode.app.client.github.data.GhRepo
import com.gencode.app.client.github.data.GitHubAccount
import com.gencode.app.client.github.data.GitHubApi
import com.gencode.app.client.github.data.GitHubException
import com.gencode.app.client.github.data.GitHubLogic
import com.gencode.app.client.github.data.GitHubTask
import com.gencode.app.client.github.data.GitHubTaskStore
import com.gencode.app.client.github.data.GitHubTaskTracker
import com.gencode.app.client.github.data.GitHubTokenStore
import com.gencode.app.client.github.data.WorkflowStatus
import com.gencode.app.core.pairing.BlobStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GitHubUiState(
    /** Depo okundu mu (okunana kadar ekran boş bekler). */
    val ready: Boolean = false,
    val hasToken: Boolean = false,
    val tokenKind: GitHubLogic.TokenKind? = null,
    val account: GitHubAccount? = null,
    /** Token doğrulanıyor / kaydediliyor. */
    val saving: Boolean = false,
    /** Token girişi ya da doğrulaması hatası. */
    val tokenError: String? = null,
    val loadingRepos: Boolean = false,
    val repos: List<GhRepo> = emptyList(),
    val reposError: String? = null,
    /** Seçili repo (`owner/name`). */
    val selected: String? = null,
    val workflow: WorkflowStatus? = null,
    /** Her başarılı token kaydında artar (ekran "değiştir" formunu kapatır). */
    val tokenVersion: Int = 0,
    // ---- Talimat gönderme (seçili repoda OpenCode hazırken) ----
    /** Seçili repodaki açık issue ve PR'lar. */
    val items: List<GhIssue> = emptyList(),
    val loadingItems: Boolean = false,
    val itemsError: String? = null,
    /** Talimatın gideceği issue/PR numarası. */
    val target: Int? = null,
    val sending: Boolean = false,
    val sendError: String? = null,
    /** Her başarılı gönderimde artar (ekran talimat alanını temizler). */
    val sentVersion: Int = 0,
    /** Seçili repoya gönderilmiş talimatlar (en yeni önce). */
    val tasks: List<GitHubTask> = emptyList(),
    /** OpenCode'un seçili repoda açtığı son PR'lar. */
    val pulls: List<GhPull> = emptyList(),
    val tracking: Boolean = false,
    val trackError: String? = null,
)

/**
 * KUMANDA → Git → GitHub görevleri. Fine-grained token'ı doğrulayıp şifreli saklar, token'ın gördüğü repoları listeler
 * ve seçili repoda OpenCode workflow'unun (`.github/workflows/opencode.yml`) olup olmadığına bakar. Workflow hazırsa
 * açık bir issue/PR'a `/opencode <talimat>` yorumu atar, ilgili Actions çalışmasının durumunu ve OpenCode'un açtığı
 * PR'ı belirli aralıklarla izler.
 * GenCode sunucusuna (tablete) bağlı olmak gerekmez.
 */
class GitHubViewModel(
    private val store: GitHubTokenStore,
    private val api: GitHubApi,
    private val prefs: SharedPreferences,
    private val taskStore: GitHubTaskStore,
    private val tracker: GitHubTaskTracker = GitHubTaskTracker(api),
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val _ui = MutableStateFlow(GitHubUiState())
    val ui: StateFlow<GitHubUiState> = _ui.asStateFlow()

    private var token: String? = null
    private var loadJob: Job? = null
    private var workflowJob: Job? = null
    private var itemsJob: Job? = null
    private var pollJob: Job? = null

    /** Tüm repoların görevleri (en yeni önce); ekranda yalnızca seçili repoya ait olanlar gösterilir. */
    private var allTasks: List<GitHubTask> = emptyList()

    init {
        viewModelScope.launch {
            token = store.read()
            allTasks = taskStore.read()
            val t = token
            _ui.update {
                it.copy(
                    ready = true,
                    hasToken = t != null,
                    tokenKind = t?.let(GitHubLogic::tokenKind),
                    selected = if (t != null) prefs.getString(KEY_SELECTED, null) else null,
                ).withTasks()
            }
            if (t != null) refresh()
        }
    }

    /** Yapıştırılan token'ı GitHub'a sorarak doğrular; geçerliyse şifreli kaydeder ve repoları yükler. */
    fun saveToken(input: String) {
        val candidate = GitHubLogic.cleanToken(input)
        if (candidate.isEmpty() || _ui.value.saving) return
        _ui.update { it.copy(saving = true, tokenError = null) }
        viewModelScope.launch {
            try {
                val account = api.account(candidate)
                store.save(candidate)
                token = candidate
                prefs.edit().remove(KEY_SELECTED).apply()
                stopRepoWork()
                _ui.update {
                    it.copy(
                        items = emptyList(),
                        target = null,
                        pulls = emptyList(),
                        tasks = emptyList(),
                        hasToken = true,
                        tokenKind = GitHubLogic.tokenKind(candidate),
                        account = account,
                        repos = emptyList(),
                        reposError = null,
                        selected = null,
                        workflow = null,
                        tokenVersion = it.tokenVersion + 1,
                    )
                }
                loadRepos(candidate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: GitHubException) {
                _ui.update { it.copy(tokenError = e.userMessage) }
            } finally {
                _ui.update { it.copy(saving = false) }
            }
        }
    }

    /** Token'ı cihazdan siler. GitHub'daki token geçerli kalır; iptali GitHub ayarlarından yapılır. */
    fun removeToken() {
        loadJob?.cancel()
        workflowJob?.cancel()
        stopRepoWork()
        token = null
        allTasks = emptyList()
        taskStore.clear()
        prefs.edit().remove(KEY_SELECTED).apply()
        _ui.value = GitHubUiState(ready = true)
        viewModelScope.launch { store.clear() }
    }

    /** Hesabı, repo listesini ve seçili reponun workflow durumunu yeniden okur. */
    fun refresh() {
        val t = token ?: return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _ui.update { it.copy(loadingRepos = true, tokenError = null) }
            try {
                val account = api.account(t)
                _ui.update { it.copy(account = account) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GitHubException) {
                _ui.update { it.copy(tokenError = e.userMessage, loadingRepos = false) }
                return@launch
            }
            loadReposNow(t)
        }
    }

    fun selectRepo(fullName: String?) {
        prefs.edit().apply { if (fullName == null) remove(KEY_SELECTED) else putString(KEY_SELECTED, fullName) }.apply()
        stopRepoWork()
        _ui.update {
            it.copy(
                selected = fullName, workflow = null, items = emptyList(), itemsError = null, target = null,
                sendError = null, pulls = emptyList(), trackError = null,
            ).withTasks()
        }
        if (fullName != null) checkWorkflow()
    }

    /** Seçili repoda OpenCode workflow'unu (yeniden) arar. */
    fun checkWorkflow() {
        val t = token ?: return
        val repo = _ui.value.repos.firstOrNull { it.fullName == _ui.value.selected } ?: return
        workflowJob?.cancel()
        workflowJob = viewModelScope.launch {
            _ui.update { it.copy(workflow = WorkflowStatus.Checking) }
            val status = api.openCodeWorkflowStatus(t, repo.owner.login, repo.name)
            _ui.update { if (it.selected == repo.fullName) it.copy(workflow = status) else it }
            if (_ui.value.selected == repo.fullName && status is WorkflowStatus.Found && status.active) {
                loadItems()
                startTracking(loadPulls = true)
            }
        }
    }

    private fun selectedRepo(): GhRepo? = _ui.value.repos.firstOrNull { it.fullName == _ui.value.selected }

    private fun workflowId(): Long? = (_ui.value.workflow as? WorkflowStatus.Found)?.workflow?.id

    private fun GitHubUiState.withTasks(): GitHubUiState = copy(tasks = allTasks.filter { it.repo == selected })

    private fun stopRepoWork() {
        itemsJob?.cancel()
        pollJob?.cancel()
        _ui.update { it.copy(loadingItems = false, tracking = false) }
    }

    /** Seçili repodaki açık issue ve PR'ları (yeniden) okur. */
    fun loadItems() {
        val t = token ?: return
        val repo = selectedRepo() ?: return
        itemsJob?.cancel()
        itemsJob = viewModelScope.launch {
            _ui.update { it.copy(loadingItems = true, itemsError = null) }
            try {
                val items = api.openItems(t, repo.owner.login, repo.name)
                _ui.update { s ->
                    if (s.selected != repo.fullName) return@update s
                    s.copy(items = items, target = s.target?.takeIf { n -> items.any { it.number == n } })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GitHubException) {
                _ui.update { if (it.selected == repo.fullName) it.copy(itemsError = e.userMessage) else it }
            } finally {
                _ui.update { it.copy(loadingItems = false) }
            }
        }
    }

    fun selectTarget(number: Int?) {
        _ui.update { it.copy(target = number, sendError = null) }
    }

    /** Seçili issue/PR'a `/opencode <talimat>` yorumu atar ve görevi izlemeye başlar. */
    fun sendInstruction(instruction: String) {
        val t = token ?: return
        val repo = selectedRepo() ?: return
        val s0 = _ui.value
        if (s0.sending) return
        val item = s0.items.firstOrNull { it.number == s0.target }
        if (item == null) {
            _ui.update { it.copy(sendError = "Önce bir issue ya da PR seç.") }
            return
        }
        val body = GitHubLogic.instructionComment(instruction)
        if (body == null) {
            _ui.update { it.copy(sendError = if (instruction.isBlank() || instruction.trim() in setOf("/opencode", "/oc")) "Talimat boş olamaz." else "Talimat çok uzun.") }
            return
        }
        _ui.update { it.copy(sending = true, sendError = null) }
        viewModelScope.launch {
            try {
                val comment = api.postComment(t, repo.owner.login, repo.name, item.number, body)
                val task = GitHubTask(
                    repo = repo.fullName,
                    number = item.number,
                    title = item.title,
                    isPullRequest = item.isPullRequest,
                    instruction = body.removePrefix(GitHubLogic.COMMAND).trim(),
                    commentId = comment.id,
                    commentUrl = comment.htmlUrl,
                    commentedAt = comment.createdAt,
                    prNumber = if (item.isPullRequest) item.number else null,
                    prUrl = if (item.isPullRequest) item.htmlUrl else null,
                )
                saveTasks(listOf(task) + allTasks)
                _ui.update { it.copy(sentVersion = it.sentVersion + 1) }
                startTracking(loadPulls = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: GitHubException) {
                _ui.update { it.copy(sendError = e.userMessage) }
            } finally {
                _ui.update { it.copy(sending = false) }
            }
        }
    }

    /** Listeden kaldırır (GitHub'daki yorum ve çalışma etkilenmez). */
    fun removeTask(commentId: Long) {
        saveTasks(allTasks.filterNot { it.commentId == commentId })
    }

    /** Durumları ve OpenCode PR'larını hemen yeniden okur. */
    fun refreshTasks() = startTracking(loadPulls = true)

    private fun saveTasks(tasks: List<GitHubTask>) {
        allTasks = tasks.take(GitHubLogic.MAX_TASKS)
        taskStore.write(allTasks)
        _ui.update { it.withTasks() }
    }

    /**
     * İzlenmesi gereken görev kaldıkça her [POLL_INTERVAL_MS]'de bir Actions çalışmalarını ve OpenCode PR'larını okur.
     * Ekran kapalıyken de ViewModel yaşadıkça sürer; görevler bitince ya da süre dolunca kendiliğinden durur.
     */
    private fun startTracking(loadPulls: Boolean) {
        val t = token ?: return
        val repo = selectedRepo() ?: return
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            var first = true
            _ui.update { it.copy(tracking = true) }
            try {
                while (true) {
                    try {
                        val mine = allTasks.filter { it.repo == repo.fullName }
                        val result = tracker.refresh(
                            t, repo.owner.login, repo.name, workflowId(), mine, clock(),
                            alwaysLoadPulls = first && loadPulls,
                        )
                        if (_ui.value.selected != repo.fullName) return@launch
                        val byId = result.tasks.associateBy { it.commentId }
                        if (result.tasks != mine) saveTasks(allTasks.map { byId[it.commentId] ?: it })
                        _ui.update { s -> s.copy(trackError = null, pulls = result.pulls ?: s.pulls) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: GitHubException) {
                        _ui.update { it.copy(trackError = e.userMessage) }
                    }
                    first = false
                    val now = clock()
                    if (allTasks.none { it.repo == repo.fullName && GitHubLogic.needsPolling(it, now) }) break
                    delay(POLL_INTERVAL_MS)
                }
            } finally {
                _ui.update { it.copy(tracking = false) }
            }
        }
    }

    private fun loadRepos(t: String) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch { loadReposNow(t) }
    }

    private suspend fun loadReposNow(t: String) {
        _ui.update { it.copy(loadingRepos = true, reposError = null) }
        try {
            val repos = api.repos(t)
            _ui.update { s ->
                // Seçili repo artık token'ın erişiminde değilse seçim kaldırılır.
                val keep = s.selected?.takeIf { sel -> repos.any { it.fullName == sel } }
                if (keep == null && s.selected != null) prefs.edit().remove(KEY_SELECTED).apply()
                s.copy(repos = repos, selected = keep, workflow = if (keep == null) null else s.workflow)
            }
            if (_ui.value.selected != null) checkWorkflow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: GitHubException) {
            _ui.update { it.copy(reposError = e.userMessage) }
        } finally {
            _ui.update { it.copy(loadingRepos = false) }
        }
    }

    companion object {
        private const val KEY_SELECTED = "selected_repo"
        private const val KEY_TASKS = "tasks"
        const val POLL_INTERVAL_MS = 10_000L

        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY]!!
                val prefs = app.getSharedPreferences("gencode_github", Context.MODE_PRIVATE)
                val taskBlob = object : BlobStorage {
                    override fun read(): String? = prefs.getString(KEY_TASKS, null)
                    override fun write(value: String) = prefs.edit().putString(KEY_TASKS, value).apply()
                }
                GitHubViewModel(GitHubTokenStore.create(app), GitHubApi(), prefs, GitHubTaskStore(taskBlob))
            }
        }
    }
}
