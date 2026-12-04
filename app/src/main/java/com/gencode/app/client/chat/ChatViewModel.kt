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
import com.gencode.app.client.chat.data.SessionRuntime
import com.gencode.app.client.chat.data.StreamState
import com.gencode.app.client.connection.ConnectionManager
import com.gencode.app.client.connection.ConnectionState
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
) {
    val activeSession: SessionInfo? get() = sessions.firstOrNull { it.id == activeSessionId }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val manager: ConnectionManager,
    private val repo: ChatRepository,
) : ViewModel() {

    private val activeId = MutableStateFlow<String?>(null)
    private val creating = MutableStateFlow(false)
    private val draft = MutableStateFlow("")

    private val _messages = Channel<UiMessage>(Channel.BUFFERED)
    val messages: Flow<UiMessage> = _messages.receiveAsFlow()

    private val items: Flow<List<ChatItem>> = activeId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else repo.timeline(id)
    }

    val ui: StateFlow<ChatUiState> = combine(
        combine(manager.state, repo.streamState, creating) { c, s, cr -> Triple(c, s, cr) },
        combine(repo.sessions, activeId, repo.runtime) { s, a, r -> Triple(s, a, r) },
        items,
        draft,
    ) { (conn, stream, creatingNow), (sessions, active, runtimes), list, draftText ->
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
                    }
                    else -> repo.stop()
                }
            }
        }
        // İlk oturum listesi gelince en son kullanılanı seç.
        viewModelScope.launch {
            repo.sessions.collect { list ->
                if (activeId.value == null) {
                    list.filter { it.parentId == null }.maxByOrNull { it.updatedAt }?.let { activeId.value = it.id }
                }
            }
        }
    }

    fun selectSession(id: String) { activeId.value = id }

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
                repo.send(id, trimmed)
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
                ChatViewModel(app.connectionManager, repo)
            }
        }
    }
}
