package com.gencode.app.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * `GET /api/events` SSE akışının olayları. Her olay tek bir JSON nesnesidir; `type` alanı olay türünü söyler
 * ve SSE çerçevesinin `event:` satırıyla aynıdır. Tüm olay adları [SerialName] ile sabitlenmiştir.
 *
 * Akış canlıdır: tekrar oynatma (replay) yoktur. Bağlantı kopup yeniden kurulduğunda veya
 * `resync = true` taşıyan bir olay geldiğinde kumanda oturum durumunu yeniden okumalıdır.
 */
@Serializable
sealed interface GenCodeEvent {

    /** Olay belirli bir oturuma aitse kimliği; genel olaylarda null. `?sessionId=` süzgeci bunu kullanır. */
    val sessionId: String? get() = null

    /** Kumanda akışa bağlandığında ilk gelen olay. */
    @Serializable
    @SerialName("stream.ready")
    data class StreamReady(
        /** GenCode sunucusunun OpenCode ile bağlantısı şu an açık mı. */
        val openCodeConnected: Boolean,
        /** Her zaman true: bağlanır bağlanmaz durumu GET /api/sessions ile tazele. */
        val resync: Boolean = true,
    ) : GenCodeEvent

    /** OpenCode bağlantısının durumu değişti (koptu / yeniden kuruldu). */
    @Serializable
    @SerialName("opencode.status")
    data class OpenCodeStatus(
        val running: Boolean,
        val message: String? = null,
        /** true: kopukluk sırasında olaylar kaçırılmış olabilir, durumu yeniden oku. */
        val resync: Boolean = false,
    ) : GenCodeEvent

    @Serializable
    @SerialName("session.created")
    data class SessionCreated(
        override val sessionId: String,
        val title: String? = null,
        val directory: String? = null,
        val parentId: String? = null,
    ) : GenCodeEvent

    @Serializable
    @SerialName("session.renamed")
    data class SessionRenamed(
        override val sessionId: String,
        val title: String,
    ) : GenCodeEvent

    @Serializable
    @SerialName("session.deleted")
    data class SessionDeleted(override val sessionId: String) : GenCodeEvent

    /** Oturumun çalışma durumu değişti. */
    @Serializable
    @SerialName("session.state")
    data class SessionState(
        override val sessionId: String,
        val state: SessionRunState,
        /** INTERRUPTED'da neden (user, shutdown...), RETRYING/FAILED'da hata metni. */
        val message: String? = null,
        val attempt: Int? = null,
        /** RETRYING: bir sonraki denemenin zamanı (epoch ms). */
        val retryAtMillis: Long? = null,
    ) : GenCodeEvent

    /** Asistan metninin yeni parçası. Aynı [messageId] + [partIndex] parçaları sırayla birleştirilir. */
    @Serializable
    @SerialName("message.text.delta")
    data class TextDelta(
        override val sessionId: String,
        val messageId: String,
        val partIndex: Int,
        val delta: String,
    ) : GenCodeEvent

    /** Metin parçası tamamlandı; [text] parçanın tam halidir (kaçan delta olduysa bununla düzelt). */
    @Serializable
    @SerialName("message.text.end")
    data class TextEnd(
        override val sessionId: String,
        val messageId: String,
        val partIndex: Int,
        val text: String,
    ) : GenCodeEvent

    @Serializable
    @SerialName("message.reasoning.delta")
    data class ReasoningDelta(
        override val sessionId: String,
        val messageId: String,
        val partIndex: Int,
        val delta: String,
    ) : GenCodeEvent

    @Serializable
    @SerialName("message.reasoning.end")
    data class ReasoningEnd(
        override val sessionId: String,
        val messageId: String,
        val partIndex: Int,
        val text: String,
    ) : GenCodeEvent

    /** Model bir aracı çağırmaya başladı (girdi henüz akıyor). */
    @Serializable
    @SerialName("tool.started")
    data class ToolStarted(
        override val sessionId: String,
        val messageId: String,
        val toolId: String,
        val name: String,
    ) : GenCodeEvent

    /** Aracın girdisi tamamlandı, çalıştırılıyor. [name] bilinmiyorsa null. */
    @Serializable
    @SerialName("tool.called")
    data class ToolCalled(
        override val sessionId: String,
        val messageId: String,
        val toolId: String,
        val name: String? = null,
        val input: JsonObject = JsonObject(emptyMap()),
    ) : GenCodeEvent

    @Serializable
    @SerialName("tool.progress")
    data class ToolProgress(
        override val sessionId: String,
        val messageId: String,
        val toolId: String,
        val name: String? = null,
        val metadata: JsonObject = JsonObject(emptyMap()),
    ) : GenCodeEvent

    /** Araç bitti. Çıktı mobil için [MAX_OUTPUT_CHARS] karakterle kısaltılır. */
    @Serializable
    @SerialName("tool.finished")
    data class ToolFinished(
        override val sessionId: String,
        val messageId: String,
        val toolId: String,
        val name: String? = null,
        val success: Boolean,
        val output: String? = null,
        val outputTruncated: Boolean = false,
        val error: String? = null,
    ) : GenCodeEvent {
        companion object { const val MAX_OUTPUT_CHARS = 8_000 }
    }

    /** OpenCode bir dosya değişikliği / komut çalıştırma için onay istiyor. Yanıt: POST /api/permissions/{permissionId}. */
    @Serializable
    @SerialName("permission.asked")
    data class PermissionAsked(
        val permissionId: String,
        override val sessionId: String,
        /** OpenCode'un eylem adı (ör. "edit", "bash"). */
        val action: String,
        /** Eylemin dokunduğu kaynaklar: dosya yolları, komut satırı vb. */
        val resources: List<String> = emptyList(),
        val message: String? = null,
        val metadata: JsonObject? = null,
    ) : GenCodeEvent

    @Serializable
    @SerialName("permission.replied")
    data class PermissionReplied(
        val permissionId: String,
        override val sessionId: String,
        val decision: PermissionDecision,
    ) : GenCodeEvent

    /** Oturumda bir hata oluştu. [kind] OpenCode'un hata türü, [message] okunur metin. */
    @Serializable
    @SerialName("error")
    data class Error(
        override val sessionId: String? = null,
        val messageId: String? = null,
        val kind: String,
        val message: String,
    ) : GenCodeEvent
}
