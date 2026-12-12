package com.gencode.app.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * GenCode'un kendi sade veri modelleri. OpenCode'un alan adlarından bilerek bağımsızdır:
 * OpenCode API'si değişirse yalnızca `server/proxy` katmanındaki eşleştirme güncellenir,
 * bu modeller (ve kumanda) değişmez.
 */

/** Tüm hata yanıtlarının gövdesi. [message] kullanıcıya gösterilebilir Türkçe metindir. */
@Serializable
data class ApiError(
    /** Makine okunur kod: bad_request, not_found, conflict, opencode_unavailable, opencode_auth_failed, opencode_error, providers_exhausted. */
    val code: String,
    val message: String,
    /** 503'te kaç saniye sonra yeniden denenmesi gerektiği (Retry-After başlığıyla aynı). */
    val retryAfterSeconds: Int? = null,
    /** Teknik ayrıntı (OpenCode'un hata metni vb.); arayüzde gizlenebilir. */
    val detail: String? = null,
)

/** "sağlayıcı/model" çifti. [variant] OpenCode'un model varyantıdır (ör. düşünme düzeyi), çoğu zaman null. */
@Serializable
data class ModelRef(
    val providerId: String,
    val modelId: String,
    val variant: String? = null,
)

@Serializable
data class SessionInfo(
    val id: String,
    val title: String? = null,
    /** Oturumun çalıştığı proje dizini (tabletteki, proot içindeki yol). */
    val directory: String? = null,
    val projectId: String? = null,
    val parentId: String? = null,
    val agent: String? = null,
    val model: ModelRef? = null,
    /** Unix epoch milisaniye. */
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    /** Oturumun şimdiye kadarki maliyeti (USD). */
    val cost: Double? = null,
    /** Oturumun şimdiye kadarki token harcaması. */
    val tokens: TokenUsage? = null,
)

@Serializable
data class SessionListResponse(val sessions: List<SessionInfo>)

@Serializable
data class CreateSessionRequest(
    val title: String? = null,
    /** Proje dizini. Boşsa OpenCode'un çalışma dizini kullanılır. Mutlak yol olmalıdır. */
    val directory: String? = null,
    val model: ModelRef? = null,
    val agent: String? = null,
    val parentId: String? = null,
)

/** İletilme biçimi: [STEER] çalışan ajanı yönlendirir, [QUEUE] çalışan iş bitince sıraya girer. */
@Serializable
enum class PromptDelivery {
    @SerialName("steer") STEER,
    @SerialName("queue") QUEUE,
}

@Serializable
data class PromptRequest(
    val text: String,
    /** Doluysa yönergeden önce oturumun modeli bu modele çevrilir. Model değişmediyse göndermeye gerek yok. */
    val model: ModelRef? = null,
    val delivery: PromptDelivery? = null,
)

/** Yönerge OpenCode kuyruğuna alındı. Yanıtın kendisi `/api/events` akışıyla gelir. */
@Serializable
data class PromptResponse(val sessionId: String, val messageId: String)

@Serializable
data class AbortResponse(
    /** false: o an çalışan bir iş yoktu. */
    val aborted: Boolean,
)

@Serializable
enum class PermissionDecision {
    /** Yalnızca bu istek için izin ver. */
    @SerialName("once") ONCE,
    /** Bu tür istekler için kalıcı izin ver. */
    @SerialName("always") ALWAYS,
    /** Reddet. */
    @SerialName("reject") REJECT,
}

@Serializable
data class PermissionReplyRequest(
    val decision: PermissionDecision,
    /** İsteğe bağlı ipucu: sunucu izni kendi bulamazsa bunu kullanır. */
    val sessionId: String? = null,
)

@Serializable
data class PermissionReplyResponse(
    val permissionId: String,
    val sessionId: String,
    val decision: PermissionDecision,
)

/** Oturumun çalışma durumu. */
@Serializable
enum class SessionRunState {
    @SerialName("busy") BUSY,
    @SerialName("idle") IDLE,
    @SerialName("retrying") RETRYING,
    @SerialName("interrupted") INTERRUPTED,
    @SerialName("failed") FAILED,
}
