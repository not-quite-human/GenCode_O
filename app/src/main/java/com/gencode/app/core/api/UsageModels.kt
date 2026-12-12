package com.gencode.app.core.api

import kotlinx.serialization.Serializable

/** Oturumda harcanan token'lar (OpenCode `TokenUsage.Info`). */
@Serializable
data class TokenUsage(
    val input: Long = 0,
    val output: Long = 0,
    val reasoning: Long = 0,
    val cacheRead: Long = 0,
    val cacheWrite: Long = 0,
) {
    val total: Long get() = input + output + reasoning + cacheRead + cacheWrite
}

/** `GET /api/sessions/{id}/usage`: bağlam penceresi doluluğu ve maliyet. */
@Serializable
data class SessionUsage(
    val sessionId: String,
    /** Modele bir sonraki istekte gidecek bağlamın token sayısı (ölçülen ya da tahmini). Bilinmiyorsa null. */
    val contextTokens: Long? = null,
    /** Modelin bağlam penceresi (token). Bilinmiyorsa null. */
    val contextLimit: Long? = null,
    /** Oturumun toplam maliyeti (USD). */
    val cost: Double? = null,
    /** Oturumun toplam token harcaması. */
    val tokens: TokenUsage? = null,
    /** Oturumun şu anki modeli. */
    val model: ModelRef? = null,
)
