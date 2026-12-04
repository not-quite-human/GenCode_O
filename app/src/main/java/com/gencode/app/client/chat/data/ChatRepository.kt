package com.gencode.app.client.chat.data

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.SessionInfo
import com.gencode.app.core.api.SessionRunState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Sohbetin tek doğruluk kaynağı. `/api/events` akışını dinler, oturum başına çizelgeyi ([ChatTimeline]) ve
 * çalışma durumunu tutar, REST eylemlerini ([ChatApi]) sarar.
 *
 * SINIRLAMA: Sunucuda geçmiş mesajları okuyan uç yok; çizelge yalnızca bu kumanda akışa bağlıyken gelen olaylardan
 * (ve bu telefondan gönderilen yönergelerden) oluşur. Uygulama kapanınca bellekteki geçmiş gider.
 */
class ChatRepository(
    private val api: ChatApi,
    private val sse: GenCodeSseClient,
    private val scope: CoroutineScope,
    private val batchWindowMillis: Long = 40,
) {
    val streamState: StateFlow<StreamState> = sse.state

    private val _sessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    val sessions: StateFlow<List<SessionInfo>> = _sessions.asStateFlow()

    private val _runtime = MutableStateFlow<Map<String, SessionRuntime>>(emptyMap())
    val runtime: StateFlow<Map<String, SessionRuntime>> = _runtime.asStateFlow()

    private val _timelines = MutableStateFlow<Map<String, List<ChatItem>>>(emptyMap())

    private var endpoint: ChatEndpoint? = null
    private var job: Job? = null

    fun timeline(sessionId: String): Flow<List<ChatItem>> =
        _timelines.map { it[sessionId].orEmpty() }.distinctUntilChanged()

    // ---- bağlantı ------------------------------------------------------------------------------

    /** Aynı adres için tekrar çağrılırsa bir şey yapmaz. */
    fun start(ep: ChatEndpoint) {
        if (ep == endpoint && job?.isActive == true) return
        stop()
        endpoint = ep
        job = scope.launch {
            sse.events(ep).batched(batchWindowMillis).collect { handle(it) }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** "Şimdi dene": bekleme süresini atlayıp akışı baştan kurar. */
    fun reconnectNow() {
        val ep = endpoint ?: return
        stop()
        start(ep)
    }

    // ---- olay işleme ---------------------------------------------------------------------------

    private fun handle(batch: List<GenCodeEvent>) {
        var resync = false
        val perSession = LinkedHashMap<String, MutableList<GenCodeEvent>>()
        for (e in batch) {
            when {
                e is GenCodeEvent.StreamReady -> resync = true
                e is GenCodeEvent.OpenCodeStatus -> if (e.resync) resync = true
            }
            e.sessionId?.let { perSession.getOrPut(it) { ArrayList() }.add(e) }
        }

        if (resync) {
            // Kopukluk sırasında bitiş olayları kaçmış olabilir: takılı "akıyor/çalışıyor" göstergelerini temizle.
            _runtime.value = emptyMap()
            _timelines.update { m -> m.mapValues { ChatTimeline.finishStreaming(it.value) } }
            refreshSessions()
        }

        if (perSession.isEmpty()) return

        _timelines.update { m ->
            val next = LinkedHashMap(m)
            for ((id, events) in perSession) {
                if (events.any { it is GenCodeEvent.SessionDeleted }) {
                    next.remove(id)
                } else {
                    next[id] = ChatTimeline.reduce(m[id].orEmpty(), events)
                }
            }
            next
        }
        _runtime.update { m -> reduceRuntime(m, perSession) }
        applySessionEvents(perSession)
    }

    private fun reduceRuntime(
        current: Map<String, SessionRuntime>,
        perSession: Map<String, List<GenCodeEvent>>,
    ): Map<String, SessionRuntime> {
        val next = HashMap(current)
        for ((id, events) in perSession) {
            for (e in events) {
                when (e) {
                    is GenCodeEvent.SessionState ->
                        next[id] = SessionRuntime(e.state, e.message, e.attempt, e.retryAtMillis)
                    is GenCodeEvent.SessionDeleted -> next.remove(id)
                    // Çalışma durumu olayı kaçmış olsa bile içerik akıyorsa oturum çalışıyordur.
                    is GenCodeEvent.TextDelta, is GenCodeEvent.ReasoningDelta,
                    is GenCodeEvent.ToolStarted, is GenCodeEvent.ToolCalled ->
                        if (next[id]?.isRunning != true) next[id] = SessionRuntime(SessionRunState.BUSY)
                    else -> Unit
                }
            }
        }
        return next
    }

    private fun applySessionEvents(perSession: Map<String, List<GenCodeEvent>>) {
        _sessions.update { list ->
            var out = list
            for ((id, events) in perSession) {
                for (e in events) {
                    out = when (e) {
                        is GenCodeEvent.SessionCreated ->
                            if (out.any { it.id == id }) out
                            else listOf(SessionInfo(id, e.title, e.directory, parentId = e.parentId, createdAt = nowMs(), updatedAt = nowMs())) + out
                        is GenCodeEvent.SessionRenamed -> out.map { if (it.id == id) it.copy(title = e.title) else it }
                        is GenCodeEvent.SessionDeleted -> out.filterNot { it.id == id }
                        else -> out
                    }
                }
            }
            out
        }
    }

    fun refreshSessions() {
        val ep = endpoint ?: return
        scope.launch {
            try {
                val fresh = api.listSessions(ep)
                // Henüz sunucu listesinde görünmeyen yerel (yeni açılmış) oturumları koru.
                _sessions.update { old ->
                    val ids = fresh.mapTo(HashSet()) { it.id }
                    (fresh + old.filter { it.id !in ids && nowMs() - it.createdAt < 60_000 })
                        .sortedByDescending { it.updatedAt }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ApiException) {
                // Sessiz: bağlantı çubuğu zaten durumu gösteriyor; çekmece "yenile" ile tekrar denenir.
            }
        }
    }

    // ---- eylemler ------------------------------------------------------------------------------

    suspend fun createSession(title: String? = null): SessionInfo {
        val s = api.createSession(requireEndpoint(), title)
        _sessions.update { listOf(s) + it.filterNot { o -> o.id == s.id } }
        return s
    }

    /** Yönergeyi çizelgeye iyimser ekler, sunucuya yollar. Başarısızsa mesaj "gönderilemedi" olur ve istisna fırlar. */
    suspend fun send(sessionId: String, text: String) {
        val key = "u:${UUID.randomUUID()}"
        updateTimeline(sessionId) { it + UserItem(key, text, SendState.SENDING) }
        try {
            api.prompt(requireEndpoint(), sessionId, text)
            updateTimeline(sessionId) { l -> l.replaceKey(key) { (it as UserItem).copy(sendState = SendState.SENT) } }
            _runtime.update { if (it[sessionId]?.isRunning == true) it else it + (sessionId to SessionRuntime(SessionRunState.BUSY)) }
        } catch (e: ApiException) {
            updateTimeline(sessionId) { l ->
                l.replaceKey(key) { (it as UserItem).copy(sendState = SendState.FAILED, error = e.userMessage) }
            }
            throw e
        }
    }

    suspend fun abort(sessionId: String) {
        val aborted = api.abort(requireEndpoint(), sessionId)
        if (!aborted) _runtime.update { it + (sessionId to SessionRuntime(SessionRunState.IDLE)) }
    }

    suspend fun replyPermission(sessionId: String, permissionId: String, decision: PermissionDecision) {
        val key = "perm:$permissionId"
        updateTimeline(sessionId) { l ->
            l.replaceKey(key) { (it as PermissionItem).copy(status = PermissionStatus.SENDING, error = null) }
        }
        try {
            api.replyPermission(requireEndpoint(), sessionId, permissionId, decision)
            updateTimeline(sessionId) { l ->
                l.replaceKey(key) { (it as PermissionItem).copy(status = PermissionStatus.RESOLVED, decision = decision) }
            }
        } catch (e: ApiException) {
            updateTimeline(sessionId) { l ->
                l.replaceKey(key) { (it as PermissionItem).copy(status = PermissionStatus.PENDING, error = e.userMessage) }
            }
            throw e
        }
    }

    // ---- yardımcılar ---------------------------------------------------------------------------

    private fun requireEndpoint(): ChatEndpoint =
        endpoint ?: throw ApiException(null, "Sunucuya bağlı değil.")

    private fun updateTimeline(sessionId: String, f: (List<ChatItem>) -> List<ChatItem>) {
        _timelines.update { m -> m + (sessionId to f(m[sessionId].orEmpty())) }
    }

    private inline fun List<ChatItem>.replaceKey(key: String, f: (ChatItem) -> ChatItem): List<ChatItem> =
        map { if (it.key == key) f(it) else it }

    private fun nowMs() = System.currentTimeMillis()
}

/**
 * Olayları [windowMillis] penceresinde toplayıp liste olarak verir. Metin parçaları saniyede onlarca kez
 * geldiği için her biri için ayrı yeniden çizim yapmak yerine ~25 kare/sn'ye indirir.
 */
internal fun <T> Flow<T>.batched(windowMillis: Long): Flow<List<T>> = channelFlow {
    val ch = Channel<T>(Channel.UNLIMITED)
    launch {
        try {
            collect { ch.send(it) }
            ch.close()
        } catch (e: Throwable) {
            ch.close(e)
            throw e
        }
    }
    for (first in ch) {
        val batch = arrayListOf(first)
        delay(windowMillis)
        while (true) batch.add(ch.tryReceive().getOrNull() ?: break)
        send(batch)
    }
}
