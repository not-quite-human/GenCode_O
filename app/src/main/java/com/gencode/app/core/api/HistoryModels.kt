package com.gencode.app.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `GET /api/sessions/{id}/messages`: oturumun geçmişi. OpenCode'da saklanan mesajlar, kumandanın zaten bildiği
 * canlı olay biçimine ([GenCodeEvent]) çevrilerek gönderilir; böylece kumanda geçmişi de canlı akışı da aynı
 * indirgeyiciyle (ChatTimeline) çizelgeye dönüştürür ve öğe anahtarları iki yolda da aynı olur.
 *
 * Kullanıcı yönergeleri canlı akışta olay olarak gelmediği için ayrı bir tür ([HistoryEntry.User]) taşır.
 */
@Serializable
sealed interface HistoryEntry {

    /** Kullanıcının yönergesi. [messageId] yönerge gönderilirken dönen kimlikle aynıdır. */
    @Serializable
    @SerialName("user")
    data class User(
        val messageId: String,
        val text: String,
        /** Unix epoch milisaniye. */
        val createdAt: Long = 0,
    ) : HistoryEntry

    /** Asistan mesajının bir parçası (metin, düşünce, araç, hata) ya da bekleyen soru / izin. */
    @Serializable
    @SerialName("event")
    data class Event(val event: GenCodeEvent) : HistoryEntry
}

@Serializable
data class SessionHistoryResponse(
    val sessionId: String,
    /** Eskiden yeniye sıralı. */
    val entries: List<HistoryEntry>,
    /** true: daha eski mesajlar da var (yalnızca son [entries] gönderildi). */
    val hasMore: Boolean = false,
)
