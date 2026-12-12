package com.gencode.app.server.proxy

import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.PromptResponse
import com.gencode.app.core.api.ProviderInfo
import com.gencode.app.core.api.FileChange
import com.gencode.app.core.api.SessionHistoryResponse
import com.gencode.app.core.api.SessionInfo
import com.gencode.app.core.api.SessionUsage
import kotlinx.serialization.json.JsonObject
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

    /** Oturumun son [limit] mesajı, kumandanın çizelge biçiminde (eskiden yeniye). */
    suspend fun sessionHistory(sessionId: String, limit: Int): SessionHistoryResponse

    /** Yapay zekânın değiştirdiği dosyalar: [wholeSession] false ise yalnızca son yönergenin turu. */
    suspend fun sessionDiff(sessionId: String, wholeSession: Boolean): List<FileChange>

    /** Bağlam penceresi doluluğu, maliyet ve token harcaması. */
    suspend fun sessionUsage(sessionId: String): SessionUsage

    /** Oturumu kalıcı olarak siler. */
    suspend fun deleteSession(sessionId: String)

    /** true: çalışan bir iş durduruldu; false: zaten çalışan yoktu. */
    suspend fun abort(sessionId: String): Boolean

    suspend fun replyPermission(sessionId: String, permissionId: String, decision: PermissionDecision)

    /** Şu an yanıt bekleyen izin istekleri (OpenCode'un varsayılan çalışma dizini için). */
    suspend fun listPendingPermissions(): List<GenCodeEvent.PermissionAsked>

    /** Yapay zekânın sorduğu bir forma yanıt verir ([answer]: alan anahtarı → değer). */
    suspend fun replyForm(sessionId: String, formId: String, answer: JsonObject)

    /** Soruyu yanıtlamadan vazgeçer. */
    suspend fun cancelForm(sessionId: String, formId: String)

    /** Şu an yanıt bekleyen sorular. */
    suspend fun listPendingForms(): List<GenCodeEvent.FormAsked>

    /** OpenCode'un tanıdığı sağlayıcılar (API anahtarı girmek için). */
    suspend fun listProviders(): List<ProviderInfo>

    /** [providerId] sağlayıcısı için API anahtarını OpenCode'un kimlik deposuna yazar; entegrasyon kimliğini döndürür. */
    suspend fun saveApiKey(providerId: String, apiKey: String, label: String?): String

    /**
     * OpenCode'un kullanılabilir (etkin, sağlayıcısı bağlı) modelleri. Anahtarlar OpenCode'dadır; GenCode yalnızca listeyi okur.
     */
    suspend fun listModels(): List<AvailableModel>
}

/** OpenCode'un tek bir olay akışı bağlantısı. Her `collect` yeni bir bağlantı açar. */
interface OpenCodeEventSource {
    /** Ham `data:` yüklerini (JSON metni) akıtır. Bağlantı kapanırsa tamamlanır, hatada istisna fırlatır. */
    fun open(): Flow<String>
}
