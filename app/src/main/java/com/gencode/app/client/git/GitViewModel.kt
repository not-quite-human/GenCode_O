package com.gencode.app.client.git

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.GenCodeApplication
import com.gencode.app.client.chat.data.ApiException
import com.gencode.app.client.chat.data.ChatApi
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.client.chat.data.DiffLine
import com.gencode.app.client.chat.data.Diffs
import com.gencode.app.client.connection.ConnectionManager
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.client.files.data.currentEndpoint
import com.gencode.app.client.git.data.GitApi
import com.gencode.app.client.git.data.GitLogic
import com.gencode.app.core.api.GitActionResponse
import com.gencode.app.core.api.GitBranch
import com.gencode.app.core.api.GitStatusResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Sürmekte olan işlem (düğmeler kilitlenir, ilerleme gösterilir). */
enum class GitAction { COMMIT, PUSH, PULL, CHECKOUT }

data class GitUiState(
    val connected: Boolean = false,
    /** Sunucudaki depo klasörü (proot içindeki mutlak yol); seçilmediyse null. */
    val dir: String? = null,
    val loading: Boolean = false,
    val status: GitStatusResponse? = null,
    val branches: List<GitBranch> = emptyList(),
    /** Commit'e dahil edilecek dosyalar (varsayılan: hepsi). */
    val selected: Set<String> = emptySet(),
    val message: String = "",
    val action: GitAction? = null,
    /** Son yükleme hatası (durum hiç gelmediyse tam ekran gösterilir). */
    val error: String? = null,
    /** Son işlemin git çıktısı. */
    val lastOutput: String? = null,
    /** Açık diff: dosya yolu ve satırları. */
    val diffPath: String? = null,
    val diff: List<DiffLine>? = null,
)

/**
 * KUMANDA → Git ekranı: değişen dosyalar, commit, push/pull ve dal değiştirme. Komutlar sunucuda, OpenCode'un
 * çalıştığı Linux ortamında (proot Ubuntu) çalışır. Depo klasörü sunucu başına hatırlanır.
 */
class GitViewModel(
    private val manager: ConnectionManager,
    private val api: GitApi,
    private val prefs: SharedPreferences,
) : ViewModel() {

    private val _ui = MutableStateFlow(GitUiState())
    val ui: StateFlow<GitUiState> = _ui.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var loadJob: Job? = null
    private var serverId: String? = null

    init {
        viewModelScope.launch {
            manager.state.collect { c ->
                val connected = c is ConnectionState.Connected
                val id = (c as? ConnectionState.Connected)?.server?.id
                if (connected && id != serverId) {
                    // Sunucu değişti: o sunucunun klasörüne geç, eski durumu temizle.
                    serverId = id
                    _ui.value = GitUiState(connected = true, dir = prefs.getString(key(id!!), null))
                } else {
                    _ui.update { it.copy(connected = connected) }
                }
                if (connected) refresh()
            }
        }
    }

    /** Depo klasörünü seçer ve hatırlar. */
    fun setDir(dir: String) {
        val clean = dir.trim().trimEnd('/').ifEmpty { "/" }
        serverId?.let { prefs.edit().putString(key(it), clean).apply() }
        _ui.update { it.copy(dir = clean, status = null, branches = emptyList(), error = null, lastOutput = null) }
        refresh()
    }

    fun setMessage(text: String) = _ui.update { it.copy(message = text) }

    fun toggle(path: String) = _ui.update { s ->
        s.copy(selected = if (path in s.selected) s.selected - path else s.selected + path)
    }

    fun selectAll(all: Boolean) = _ui.update { s ->
        s.copy(selected = if (all) s.status?.files.orEmpty().map { it.path }.toSet() else emptySet())
    }

    fun refresh() {
        val ep = manager.currentEndpoint() ?: return
        val dir = _ui.value.dir ?: return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _ui.update { it.copy(loading = true) }
            try {
                val st = api.status(ep, dir)
                val br = runCatching { api.branches(ep, dir).branches }.getOrNull()
                _ui.update { s ->
                    s.copy(
                        status = st,
                        branches = br ?: s.branches,
                        selected = GitLogic.keepSelection(s.status, s.selected, st),
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _ui.update { it.copy(error = e.userMessage, status = null) }
            } finally {
                _ui.update { it.copy(loading = false) }
            }
        }
    }

    fun commit() {
        val s = _ui.value
        val dir = s.dir ?: return
        val files = s.status?.files.orEmpty()
        val paths = GitLogic.commitPaths(files, s.selected) ?: return
        val message = s.message
        act(GitAction.COMMIT) { ep ->
            api.commit(ep, dir, message, paths.takeIf { it.isNotEmpty() }).also {
                _ui.update { u -> u.copy(message = "") }
            }
        }
    }

    /** Ekran önce onay sorar; bu yalnızca onaydan sonra çağrılır. */
    fun push() {
        val dir = _ui.value.dir ?: return
        act(GitAction.PUSH) { ep -> api.push(ep, dir) }
    }

    fun pull() {
        val dir = _ui.value.dir ?: return
        act(GitAction.PULL) { ep -> api.pull(ep, dir) }
    }

    fun checkout(branch: String, create: Boolean = false) {
        val dir = _ui.value.dir ?: return
        act(GitAction.CHECKOUT) { ep -> api.checkout(ep, dir, branch, create) }
    }

    fun openDiff(path: String) {
        val ep = manager.currentEndpoint() ?: return
        val dir = _ui.value.dir ?: return
        _ui.update { it.copy(diffPath = path, diff = null) }
        viewModelScope.launch {
            try {
                val text = api.diff(ep, dir, path).diff
                _ui.update { if (it.diffPath == path) it.copy(diff = Diffs.parseUnified(text)) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _ui.update { it.copy(diffPath = null) }
                _messages.trySend(e.userMessage)
            }
        }
    }

    fun closeDiff() = _ui.update { it.copy(diffPath = null, diff = null) }

    private fun act(kind: GitAction, call: suspend (ChatEndpoint) -> GitActionResponse) {
        val ep = manager.currentEndpoint() ?: return
        if (_ui.value.action != null) return
        _ui.update { it.copy(action = kind, lastOutput = null) }
        viewModelScope.launch {
            try {
                val r = call(ep)
                _ui.update { it.copy(lastOutput = r.output.ifBlank { null }) }
                _messages.trySend(
                    when (kind) {
                        GitAction.COMMIT -> "Commit yapıldı."
                        GitAction.PUSH -> "Push tamamlandı."
                        GitAction.PULL -> "Pull tamamlandı."
                        GitAction.CHECKOUT -> "Dal değiştirildi."
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _messages.trySend(e.userMessage)
            } finally {
                _ui.update { it.copy(action = null) }
                refresh()
            }
        }
    }

    private fun key(serverId: String) = "dir_$serverId"

    companion object {
        /** Push/pull sunucuda 2 dakikaya kadar sürebilir. */
        private const val CALL_TIMEOUT_SECONDS = 150L

        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as GenCodeApplication
                GitViewModel(
                    app.connectionManager,
                    GitApi(ChatApi(OkHttpClient(), callTimeoutSeconds = CALL_TIMEOUT_SECONDS)),
                    app.getSharedPreferences("gencode_git", Context.MODE_PRIVATE),
                )
            }
        }
    }
}
