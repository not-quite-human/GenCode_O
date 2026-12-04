package com.gencode.app.server.proxy

import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.PromptResponse
import com.gencode.app.core.api.SessionInfo
import kotlinx.coroutines.flow.Flow

/**
 * GenCode'un OpenCode'a baktığı TEK pencere (istek/yanıt tarafı). Rotalar yalnızca bu arayüzü bilir;
 * OpenCode API'si değişirse [HttpOpenCodeGateway] ve [OpenCodeEventTranslator] güncellenir, başka yer değişmez.
 *
 * Tüm metotlar OpenCode'a ulaşılamazsa [OpenCodeUnavailableException], parola reddedilirse
 * [OpenCodeAuthException], OpenCode hata dönerse [OpenCodeHttpException] fırlatır.
 */
interface OpenCodeGateway {
    suspend fun listSessions(limit: Int? = null, directory: String? = null, search: String? = null): List<SessionInfo>

    suspend fun createSession(request: CreateSessionRequest): SessionInfo

    /** Gerekirse modeli çevirir, yönergeyi kuyruğa alır; ajan arka planda çalışır. */
    suspend fun prompt(sessionId: String, request: PromptRequest): PromptResponse

    /** true: çalışan bir iş durduruldu; false: zaten çalışan yoktu. */
    suspend fun abort(sessionId: String): Boolean

    suspend fun replyPermission(sessionId: String, permissionId: String, decision: PermissionDecision)

    /** Şu an yanıt bekleyen izin istekleri (OpenCode'un varsayılan çalışma dizini için). */
    suspend fun listPendingPermissions(): List<GenCodeEvent.PermissionAsked>
}

/** OpenCode'un tek bir olay akışı bağlantısı. Her `collect` yeni bir bağlantı açar. */
interface OpenCodeEventSource {
    /** Ham `data:` yüklerini (JSON metni) akıtır. Bağlantı kapanırsa tamamlanır, hatada istisna fırlatır. */
    fun open(): Flow<String>
}
