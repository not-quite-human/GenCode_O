package com.gencode.app.client.chat

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.GenCodeApplication
import com.gencode.app.R
import com.gencode.app.client.chat.data.ApiException
import com.gencode.app.client.chat.data.ChatApi
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.client.chat.data.ChatItem
import com.gencode.app.client.chat.data.ChatRepository
import com.gencode.app.client.chat.data.GenCodeSseClient
import com.gencode.app.client.chat.data.SessionGroupStore
import com.gencode.app.client.chat.data.SessionRuntime
import com.gencode.app.client.chat.data.StreamState
import com.gencode.app.client.chat.data.UsageLine
import com.gencode.app.client.chat.data.UsageLogic
import com.gencode.app.client.models.data.ModelsApi
import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelsResponse
import com.gencode.app.client.connection.ConnectionManager
import com.gencode.app.client.notify.ChatNotifier
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.core.api.DiffScope
import com.gencode.app.core.api.FileChange
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.SessionInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Üstteki bağlantı durumu çubuğunun içeriği. */
sealed interface ConnectionBar {
    data object Hidden : ConnectionBar
    data object NotConnected : ConnectionBar
    data object Connecting : ConnectionBar
    data class Reconnecting(val attempt: Int, val retryAtMillis: Long) : ConnectionBar
    data object Unauthorized : ConnectionBar
}

/** Tek seferlik bildirim (Snackbar). [arg] metindeki %1$s yerine geçer. */
data class UiMessage(@StringRes val res: Int, val arg: String? = null, val raw: String? = null)

data class ChatUiState(
    val bar: ConnectionBar = ConnectionBar.Hidden,
    /** Gönderme ve eylemler yalnızca bağlıyken. */
    val connected: Boolean = false,
    val sessions: List<SessionInfo> = emptyList(),
    val runtimes: Map<String, SessionRuntime> = emptyMap(),
    val activeSessionId: String? = null,
    val items: List<ChatItem> = emptyList(),
    val running: Boolean = false,
    val creatingSession: Boolean = false,
    /** Yazı kutusundaki taslak; Dosyalar ekranı ("OpenCode'a sor") buraya yazabilir ve sekme değişince korunur. */
    val draft: String = "",
    /** Grup adı → oturum kimlikleri. */
    val groups: Map<String, List<String>> = emptyMap(),
    /** Oturum arama metni. */
    val query: String = "",
    /** Seçili model varyantı ("low", "high"...); null: modelin varsayılanı. */
    val variant: String? = null,
    /** Etkin oturumun geçmişi sunucudan yükleniyor. */
    val historyLoading: Boolean = false,
    /** Etkin oturumun bağlam doluluğu ve maliyeti (ölçülemezse metin uzunluğundan tahmin). */
    val usage: UsageLine = UsageLine(0, measured = false, remainingPercent = 100, cost = null),
    /** Modeller listesi (öncelik sırası + aktif model); henüz okunmadıysa null. */
    val models: ModelsResponse? = null,
) {

    val activeSession: SessionInfo? get() = sessions.firstOrNull { it.id == activeSessionId }
}

const val CONTEXT_WINDOW_TOKENS = 200_000

/** "Değişen dosyalar" sayfasının durumu; null: sayfa kapalı. */
data class ChangesState(
    val sessionId: String,
    val scope: DiffScope = DiffScope.SESSION,
    val loading: Boolean = true,
    val files: List<FileChange> = emptyList(),
    val error: String? = null,
)

/** Seçilebilir model varyantları (null: varsayılan). */
val MODEL_VARIANTS = listOf(null, "low", "medium", "high", "max")

internal fun estimateTokens(items: List<ChatItem>): Int {
    var chars = 0
    for (i in items) {
        chars += when (i) {
            is com.gencode.app.client.chat.data.UserItem -> i.text.length
            is com.gencode.app.client.chat.data.AssistantTextItem -> i.text.length
            is com.gencode.app.client.chat.data.ReasoningItem -> i.text.length
            is com.gencode.app.client.chat.data.ToolItem -> i.input.toString().length + (i.output?.length ?: 0)
            else -> 0
        }
    }
    return chars / 4
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val manager: ConnectionManager,
    private val repo: ChatRepository,
    private val groupStore: SessionGroupStore,
    private val notifier: ChatNotifier? = null,
    private val modelsApi: ModelsApi? = null,
) : ViewModel() {

    private val models = MutableStateFlow<ModelsResponse?>(null)

    private val query = MutableStateFlow("")
    private val variant = MutableStateFlow<String?>(null)

    private val activeId = MutableStateFlow<String?>(null)
    private val creating = MutableStateFlow(false)
    private val draft = MutableStateFlow("")

    private val _changes = MutableStateFlow<ChangesState?>(null)
    val changes: StateFlow<ChangesState?> = _changes
    private var changesJob: kotlinx.coroutines.Job? = null

    private val _messages = Channel<UiMessage>(Channel.BUFFERED)
    val messages: Flow<UiMessage> = _messages.receiveAsFlow()

    private val items: Flow<List<ChatItem>> = activeId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else repo.timeline(id)
    }

    val ui: StateFlow<ChatUiState> = combine(
        combine(manager.state, repo.streamState, creating) { c, s, cr -> Triple(c, s, cr) },
        combine(repo.sessions, activeId, repo.runtime) { s, a, r -> Triple(s, a, r) },
        items,
        combine(
            draft, groupStore.groups, query, variant,
            combine(repo.historyLoading, repo.usage, models) { h, u, m -> Triple(h, u, m) },
        ) { d, g, q, v, x -> listOf(d, g, q, v, x) },
    ) { (conn, stream, creatingNow), (sessions, active, runtimes), list, extra ->
        @Suppress("UNCHECKED_CAST")
        val draftText = extra[0] as String
        @Suppress("UNCHECKED_CAST")
        val groupsNow = extra[1] as Map<String, List<String>>
        @Suppress("UNCHECKED_CAST")
        val more = extra[4] as Triple<Set<String>, Map<String, com.gencode.app.core.api.SessionUsage>, ModelsResponse?>
        val loadingNow = more.first
        val connected = conn is ConnectionState.Connected
        ChatUiState(
            bar = barFor(conn, stream),
            connected = connected,
            // Alt oturumlar (alt ajanlar) çekmecede gösterilmez.
            sessions = sessions.filter { it.parentId == null },
            runtimes = runtimes,
            activeSessionId = active,
            items = list,
            running = active?.let { runtimes[it]?.isRunning } ?: false,
            creatingSession = creatingNow,
            draft = draftText,
            groups = groupsNow,
            query = extra[2] as String,
            variant = extra[3] as String?,
            historyLoading = active != null && active in loadingNow,
            usage = UsageLogic.line(active?.let { more.second[it] }, estimateTokens(list), CONTEXT_WINDOW_TOKENS),
            models = more.third,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatUiState())

    init {
        // Bağlantı kurulunca SSE'yi başlat, kopunca durdur.
        viewModelScope.launch {
            manager.state.collect { c ->
                when (c) {
                    is ConnectionState.Connected -> {
                        repo.start(ChatEndpoint(c.baseUrl, c.token))
                        repo.refreshSessions()
                        activeId.value?.let(::loadHistory)
                        refreshModels()
                    }
                    else -> repo.stop()
                }
            }
        }
        // Uzun iş bitince / soru gelince telefona bildirim (uygulama arka plandayken).
        viewModelScope.launch {
            repo.alerts.collect { alert ->
                notifier?.notify(alert, repo.sessions.value.firstOrNull { it.id == alert.sessionId }?.title)
            }
        }
        // İlk oturum listesi gelince en son kullanılanı seç.
        viewModelScope.launch {
            repo.sessions.collect { list ->
                if (activeId.value == null) {
                    list.filter { it.parentId == null }.maxByOrNull { it.updatedAt }?.let { selectSession(it.id) }
                }
            }
        }
    }

    fun selectSession(id: String) {
        activeId.value = id
        notifier?.cancel(id)
        viewModelScope.launch { repo.refreshUsage(id) }
        loadHistory(id)
    }

    /** Oturumun geçmişini sunucudan okur; bağlı değilse bağlantı kurulunca okunur. */
    private fun loadHistory(id: String) {
        viewModelScope.launch {
            try {
                repo.loadHistory(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                // Kullanıcı bu arada başka oturuma geçtiyse eski oturumun hatasını gösterme.
                if (activeId.value == id) _messages.trySend(UiMessage(R.string.chat_err_history, raw = e.userMessage))
            }
        }
    }

    /** Etkin oturumda yapay zekânın değiştirdiği dosyaları açar (ya da [scope] değişince yeniden yükler). */
    fun openChanges(scope: DiffScope = _changes.value?.scope ?: DiffScope.SESSION) {
        val id = activeId.value ?: return
        _changes.value = ChangesState(id, scope, loading = true, files = _changes.value?.takeIf { it.scope == scope }?.files.orEmpty())
        changesJob?.cancel()
        changesJob = viewModelScope.launch {
            try {
                val files = repo.diff(id, scope)
                _changes.update { c -> c?.takeIf { it.sessionId == id && it.scope == scope }?.copy(loading = false, files = files, error = null) ?: c }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _changes.update { c -> c?.takeIf { it.sessionId == id && it.scope == scope }?.copy(loading = false, error = e.userMessage) ?: c }
            }
        }
    }

    fun closeChanges() {
        changesJob?.cancel()
        _changes.value = null
    }

    /** Modeller listesini (aktif model dahil) sunucudan okur; hata sessizce yutulur. */
    fun refreshModels() {
        val api = modelsApi ?: return
        val c = manager.state.value as? ConnectionState.Connected ?: return
        viewModelScope.launch {
            try {
                models.value = api.list(ChatEndpoint(c.baseUrl, c.token))
            } catch (e: CancellationException) {
                throw e
            } catch (_: ApiException) {
            }
        }
    }

    /** Sohbetten model seçimi: modeli aktif yapar; sonraki yönergeler bu modelle gider (kota dolarsa sıradakine geçilir). */
    fun pickModel(entry: ModelEntry) {
        val api = modelsApi ?: return
        val c = manager.state.value as? ConnectionState.Connected ?: return
        viewModelScope.launch {
            try {
                models.value = api.activate(ChatEndpoint(c.baseUrl, c.token), entry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _messages.trySend(UiMessage(R.string.chat_err_model, raw = e.userMessage))
            }
        }
    }

    fun setQuery(q: String) { query.value = q }

    fun setVariant(v: String?) { variant.value = v }

    fun createGroup(name: String) = groupStore.createGroup(name)

    fun deleteGroup(name: String) = groupStore.deleteGroup(name)

    fun assignGroup(sessionId: String, group: String?) = groupStore.assign(sessionId, group)

    fun deleteSession(id: String) {
        viewModelScope.launch {
            try {
                repo.deleteSession(id)
                groupStore.forget(id)
                if (activeId.value == id) {
                    val next = ui.value.sessions.filter { it.id != id }.maxByOrNull { it.updatedAt }?.id
                    activeId.value = next
                    next?.let(::loadHistory)
                }
            } catch (e: ApiException) {
                _messages.trySend(UiMessage(R.string.chat_err_delete_session, raw = e.userMessage))
            }
        }
    }

    fun setDraft(text: String) { draft.value = text }

    /** Taslağın sonuna (yeni satırda) ekler; boşsa doğrudan yazar. */
    fun appendToDraft(text: String) {
        draft.update { if (it.isBlank()) text else it.trimEnd() + "\n" + text }
    }

    fun refreshSessions() = repo.refreshSessions()

    fun reconnectNow() = repo.reconnectNow()

    fun newSession() {
        if (creating.value) return
        viewModelScope.launch {
            creating.value = true
            try {
                activeId.value = repo.createSession().id
            } catch (e: ApiException) {
                _messages.trySend(UiMessage(R.string.chat_err_create_session, raw = e.userMessage))
            } finally {
                creating.value = false
            }
        }
    }

    /** Etkin oturum yoksa önce oturum açar. */
    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        draft.value = ""
        viewModelScope.launch {
            try {
                val id = activeId.value ?: repo.createSession().also { activeId.value = it.id }.id
                // Düzey seçiliyse: aktif model (yoksa oturumun modeli) o düzeyle gönderilir.
                val model = variant.value?.let { v ->
                    (models.value?.active?.ref ?: ui.value.sessions.firstOrNull { it.id == id }?.model)?.copy(variant = v)
                }
                repo.send(id, trimmed, model)
            } catch (e: ApiException) {
                _messages.trySend(UiMessage(R.string.chat_err_send, raw = e.userMessage))
            }
        }
    }

    fun stop() {
        val id = activeId.value ?: return
        viewModelScope.launch {
            try {
                repo.abort(id)
            } catch (e: ApiException) {
                _messages.trySend(UiMessage(R.string.chat_err_stop, raw = e.userMessage))
            }
        }
    }

    fun replyPermission(sessionId: String, permissionId: String, decision: PermissionDecision) {
        viewModelScope.launch {
            try {
                repo.replyPermission(sessionId, permissionId, decision)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _messages.trySend(UiMessage(R.string.chat_err_permission, raw = e.userMessage))
            }
        }
    }

    /** [answer] null: soruyu yanıtlamadan kapat. */
    fun replyForm(sessionId: String, formId: String, answer: kotlinx.serialization.json.JsonObject?) {
        viewModelScope.launch {
            try {
                repo.replyForm(sessionId, formId, answer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _messages.trySend(UiMessage(R.string.chat_err_form, raw = e.userMessage))
            }
        }
    }

    override fun onCleared() {
        repo.stop()
    }

    private fun barFor(conn: ConnectionState, stream: StreamState): ConnectionBar = when {
        conn !is ConnectionState.Connected -> ConnectionBar.NotConnected
        else -> when (stream) {
            StreamState.Open -> ConnectionBar.Hidden
            StreamState.Idle, StreamState.Connecting -> ConnectionBar.Connecting
            is StreamState.Reconnecting -> ConnectionBar.Reconnecting(stream.attempt, stream.retryAtMillis)
            StreamState.Unauthorized -> ConnectionBar.Unauthorized
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as GenCodeApplication
                val http = OkHttpClient()
                val repo = ChatRepository(
                    api = ChatApi(http),
                    sse = GenCodeSseClient(http),
                    // ViewModel kapsamından bağımsız, uygulama ömürlü olmasın: onCleared'da stop() çağrılır.
                    scope = kotlinx.coroutines.CoroutineScope(
                        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
                    ),
                )
                ChatViewModel(
                    app.connectionManager, repo, SessionGroupStore(app), ChatNotifier(app),
                    ModelsApi(ChatApi(http)),
                )
            }
        }
    }
}
