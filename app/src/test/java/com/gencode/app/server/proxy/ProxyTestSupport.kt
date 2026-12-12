package com.gencode.app.server.proxy

import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.PromptResponse
import com.gencode.app.core.api.SessionInfo
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Testler için sahte OpenCode gateway'i: her işlem değiştirilebilir bir lambda'dır. */
class FakeGateway : OpenCodeGateway {
    var sessions: () -> List<SessionInfo> = { emptyList() }
    var created: CreateSessionRequest? = null
    var createSession: (CreateSessionRequest) -> SessionInfo = { SessionInfo(id = "ses_new", title = it.title) }
    var prompted = mutableListOf<Pair<String, PromptRequest>>()
    var promptFailure: Exception? = null
    var abortResult = true
    var replies = mutableListOf<Triple<String, String, PermissionDecision>>()
    var pending: List<GenCodeEvent.PermissionAsked> = emptyList()
    var models: () -> List<AvailableModel> = { emptyList() }
    val aborted = mutableListOf<String>()

    override suspend fun listSessions(limit: Int?, directory: String?, search: String?) = sessions()

    override suspend fun createSession(request: CreateSessionRequest): SessionInfo {
        created = request
        return createSession.invoke(request)
    }

    override suspend fun prompt(sessionId: String, request: PromptRequest): PromptResponse {
        promptFailure?.let { throw it }
        prompted += sessionId to request
        return PromptResponse(sessionId, "msg_1")
    }

    var history: (String, Int) -> com.gencode.app.core.api.SessionHistoryResponse =
        { id, _ -> com.gencode.app.core.api.SessionHistoryResponse(id, emptyList()) }
    override suspend fun sessionHistory(sessionId: String, limit: Int) = history(sessionId, limit)

    var diffs: (String, Boolean) -> List<com.gencode.app.core.api.FileChange> = { _, _ -> emptyList() }
    override suspend fun sessionDiff(sessionId: String, wholeSession: Boolean) = diffs(sessionId, wholeSession)

    var usage: (String) -> com.gencode.app.core.api.SessionUsage = { com.gencode.app.core.api.SessionUsage(it) }
    override suspend fun sessionUsage(sessionId: String) = usage(sessionId)

    var deleted = mutableListOf<String>()
    override suspend fun deleteSession(sessionId: String) { deleted += sessionId }

    override suspend fun abort(sessionId: String): Boolean {
        aborted += sessionId
        return abortResult
    }

    override suspend fun replyPermission(sessionId: String, permissionId: String, decision: PermissionDecision) {
        replies += Triple(sessionId, permissionId, decision)
    }

    override suspend fun listPendingPermissions() = pending

    var formReplies = mutableListOf<Triple<String, String, kotlinx.serialization.json.JsonObject?>>()
    var pendingForms: List<GenCodeEvent.FormAsked> = emptyList()
    var providers: List<com.gencode.app.core.api.ProviderInfo> = emptyList()
    var savedKeys = mutableListOf<Triple<String, String, String?>>()

    override suspend fun replyForm(sessionId: String, formId: String, answer: kotlinx.serialization.json.JsonObject) {
        formReplies += Triple(sessionId, formId, answer)
    }

    override suspend fun cancelForm(sessionId: String, formId: String) {
        formReplies += Triple(sessionId, formId, null)
    }

    override suspend fun listPendingForms() = pendingForms

    override suspend fun listProviders() = providers

    override suspend fun saveApiKey(providerId: String, apiKey: String, label: String?): String {
        savedKeys += Triple(providerId, apiKey, label)
        return providerId
    }

    override suspend fun listModels() = models()
}

/** Sıradaki bağlantı için hazırlanmış akışı verir; kuyruk boşalınca sonsuza kadar bekleyen bir akış açar. */
class FakeSource(vararg attempts: Flow<String>) : OpenCodeEventSource {
    private val queue = ArrayDeque(attempts.toList())
    var opened = 0
        private set

    override fun open(): Flow<String> {
        opened++
        return queue.removeFirstOrNull() ?: flow { awaitCancellation() }
    }

    companion object {
        /** Verilen ham olayları yayınlar, sonra bağlantıyı açık tutar. */
        fun staying(vararg raw: String): Flow<String> = flow {
            raw.forEach { emit(it) }
            awaitCancellation()
        }

        fun failing(error: Exception): Flow<String> = flow { throw error }
    }
}

class FakeLauncher(private val startOk: Boolean = true) : OpenCodeLauncher {
    val starts = java.util.concurrent.atomic.AtomicInteger()
    val restarts = java.util.concurrent.atomic.AtomicInteger()
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override suspend fun start(): LaunchResult {
        starts.incrementAndGet()
        gate?.await()
        return LaunchResult(startOk, if (startOk) null else "başlatılamadı")
    }

    override suspend fun restart(): LaunchResult {
        restarts.incrementAndGet()
        return LaunchResult(true)
    }
}

/** Koşul sağlanana kadar kısa aralıklarla yoklar; süre dolarsa `AssertionError` fırlatır. */
suspend fun awaitUntil(timeoutMs: Long = 3_000, message: String = "koşul sağlanmadı", condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        if (System.currentTimeMillis() > deadline) throw AssertionError(message)
        delay(10)
    }
}

/** OpenCode v2 olay zarfı örnekleri (şema: opencode packages/protocol/openapi.json → V2Event). */
object Raw {
    const val CONNECTED = """{"id":"evt_0","type":"server.connected","data":{"stream":"s1"}}"""
    const val TEXT_DELTA =
        """{"id":"evt_1","created":1,"type":"session.text.delta","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","ordinal":0,"delta":"Merhaba"}}"""
    const val TEXT_ENDED =
        """{"id":"evt_2","created":2,"type":"session.text.ended","durable":{"aggregateID":"ses_1","seq":3,"version":1},"data":{"sessionID":"ses_1","assistantMessageID":"msg_1","ordinal":0,"text":"Merhaba dünya"}}"""
    const val TOOL_STARTED =
        """{"id":"evt_3","created":3,"type":"session.tool.input.started","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","id":"call_1","name":"bash"}}"""
    const val TOOL_CALLED =
        """{"id":"evt_4","created":4,"type":"session.tool.called","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","id":"call_1","input":{"command":"ls"},"executed":true}}"""
    const val TOOL_SUCCESS =
        """{"id":"evt_5","created":5,"type":"session.tool.success","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","id":"call_1","content":[{"type":"text","text":"a.txt\nb.txt"}],"executed":true}}"""
    const val TOOL_FAILED =
        """{"id":"evt_6","created":6,"type":"session.tool.failed","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","id":"call_1","error":{"type":"tool","message":"izin yok"},"executed":true}}"""
    const val PERMISSION_ASKED =
        """{"id":"evt_7","created":7,"type":"permission.asked","data":{"id":"per_1","sessionID":"ses_1","action":"edit","resources":["/root/a.txt"],"message":"a.txt değiştirilecek"}}"""
    const val PERMISSION_REPLIED =
        """{"id":"evt_8","created":8,"type":"permission.replied","data":{"sessionID":"ses_1","requestID":"per_1","reply":"once"}}"""
    const val EXEC_STARTED =
        """{"id":"evt_9","created":9,"type":"session.execution.started","data":{"sessionID":"ses_1"}}"""
    const val EXEC_FAILED =
        """{"id":"evt_10","created":10,"type":"session.execution.failed","data":{"sessionID":"ses_1","error":{"type":"provider","message":"API anahtarı geçersiz"}}}"""
    const val EXEC_INTERRUPTED =
        """{"id":"evt_11","created":11,"type":"session.execution.interrupted","data":{"sessionID":"ses_1","reason":"user"}}"""

    // ---- Sahte 429 (sağlayıcı kotası / hız sınırı). Biçim: openapi.json → Session.StructuredError. ----

    /** Gemini'nin günlük ücretsiz kotası bitti: 429 + RESOURCE_EXHAUSTED, OpenCode `provider.quota` olarak sınıflar ve yeniden denemez. */
    const val STEP_FAILED_QUOTA_429 =
        """{"id":"evt_20","created":20,"type":"session.step.failed","durable":{"aggregateID":"ses_1","seq":20,"version":1},"data":{"sessionID":"ses_1","assistantMessageID":"msg_2","error":{"type":"provider.quota","message":"You exceeded your current quota, please check your plan and billing details.","status":429,"response":{"body":"{\"error\":{\"code\":429,\"status\":\"RESOURCE_EXHAUSTED\"}}"}}}}"""
    const val EXEC_FAILED_QUOTA_429 =
        """{"id":"evt_21","created":21,"type":"session.execution.failed","durable":{"aggregateID":"ses_1","seq":21,"version":1},"data":{"sessionID":"ses_1","error":{"type":"provider.quota","message":"You exceeded your current quota, please check your plan and billing details.","status":429}}}"""

    /** Hız sınırı: OpenCode yeniden deneme planlıyor (deneme 3), sağlayıcı 30 sn beklenmesini istedi. */
    const val RETRY_RATE_LIMIT_429 =
        """{"id":"evt_22","created":22,"type":"session.retry.scheduled","durable":{"aggregateID":"ses_1","seq":22,"version":1},"data":{"sessionID":"ses_1","assistantMessageID":"msg_2","attempt":3,"at":1765000000000,"error":{"type":"provider.rate-limit","message":"Rate limit reached for model","status":429,"retryAfterMs":30000}}}"""
}
