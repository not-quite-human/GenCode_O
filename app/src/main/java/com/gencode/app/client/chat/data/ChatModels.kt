package com.gencode.app.client.chat.data

import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.SessionRunState
import com.gencode.app.core.api.FormField
import kotlinx.serialization.json.JsonObject

/**
 * Sohbet ekranının zaman çizelgesi (timeline) öğeleri. Sunucu yalnızca canlı olay akışı verdiği için
 * (bkz. GenCodeEvent: "replay yoktur") çizelge, olaylardan [ChatTimeline] ile istemcide kurulur.
 *
 * Her öğenin [key]'i kararlıdır: LazyColumn anahtarı olarak kullanılır ve olaylar aynı öğeyi günceller.
 */
sealed interface ChatItem {
    val key: String
}

enum class SendState { SENDING, SENT, FAILED }

/** Kullanıcının gönderdiği yönerge (yerelde, iyimser olarak eklenir; sunucu bunu olay olarak geri yollamaz). */
data class UserItem(
    override val key: String,
    val text: String,
    val sendState: SendState = SendState.SENDING,
    val error: String? = null,
) : ChatItem

/** Asistan metin parçası. [streaming] true iken yazı canlı akıyordur. */
data class AssistantTextItem(
    override val key: String,
    val messageId: String,
    val text: String,
    val streaming: Boolean,
) : ChatItem

/** Modelin "düşünme" metni; arayüzde varsayılan olarak kapalı gösterilir. */
data class ReasoningItem(
    override val key: String,
    val messageId: String,
    val text: String,
    val streaming: Boolean,
) : ChatItem

enum class ToolStatus { PREPARING, RUNNING, SUCCESS, FAILED, INTERRUPTED }

data class ToolItem(
    override val key: String,
    val messageId: String,
    val toolId: String,
    val name: String?,
    val input: JsonObject = JsonObject(emptyMap()),
    val status: ToolStatus = ToolStatus.PREPARING,
    val output: String? = null,
    val outputTruncated: Boolean = false,
    val error: String? = null,
) : ChatItem

enum class PermissionStatus { PENDING, SENDING, RESOLVED }

data class PermissionItem(
    override val key: String,
    val permissionId: String,
    val sessionId: String,
    val action: String,
    val resources: List<String>,
    val message: String?,
    val metadata: JsonObject?,
    val status: PermissionStatus = PermissionStatus.PENDING,
    val decision: PermissionDecision? = null,
    /** Yanıt gönderilemediyse nedeni (düğmeler yeniden açılır). */
    val error: String? = null,
) : ChatItem

/**
 * Yapay zekânın kullanıcıya sorduğu soru (OpenCode "form"). Bekleyen soru seçenekleriyle gösterilir;
 * yanıtlanınca [answer] özetiyle tek satıra iner.
 */
data class FormItem(
    override val key: String,
    val formId: String,
    val sessionId: String,
    val title: String,
    val fields: List<FormField>,
    val status: PermissionStatus = PermissionStatus.PENDING,
    /** Gönderilen yanıt (alan anahtarı → değer); iptalde null. */
    val answer: JsonObject? = null,
    val cancelled: Boolean = false,
    val error: String? = null,
    /** OpenCode form metadata'sı; `kind == "question"` ise yapay zekânın `question` aracından gelir. */
    val metadata: JsonObject? = null,
) : ChatItem {
    /** Yapay zekânın `question` aracıyla sorduğu soru mu (başlık OpenCode'da sabit "Questions"). */
    val isQuestion: Boolean
        get() = (metadata?.get("kind") as? kotlinx.serialization.json.JsonPrimitive)?.content == "question"
}

data class ErrorItem(
    override val key: String,
    val kind: String,
    val message: String,
) : ChatItem

enum class NoticeKind { PROVIDER_SWITCHED, PROVIDERS_EXHAUSTED }

/**
 * Sohbet akışında ince bilgi satırı (ör. "Gemini kotası doldu, OpenRouter'a geçildi").
 * [atMillis] ilgili zaman: geçişte eski sağlayıcının, tükenmede en erkenin açılış zamanı.
 */
data class NoticeItem(
    override val key: String,
    val kind: NoticeKind,
    val text: String,
    val atMillis: Long? = null,
) : ChatItem

/** Bir oturumun çalışma durumu (SSE'den). */
data class SessionRuntime(
    val state: SessionRunState = SessionRunState.IDLE,
    val message: String? = null,
    val attempt: Int? = null,
    val retryAtMillis: Long? = null,
) {
    /** Gönder yerine Durdur gösterilsin mi. */
    val isRunning: Boolean get() = state == SessionRunState.BUSY || state == SessionRunState.RETRYING
}

/** Sunucuya bağlanmak için gereken adres + token (ConnectionState.Connected'dan gelir). */
data class ChatEndpoint(val baseUrl: String, val token: String)
