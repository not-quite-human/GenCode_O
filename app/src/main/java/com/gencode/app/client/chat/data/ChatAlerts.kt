package com.gencode.app.client.chat.data

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.SessionRunState

/** Telefona bildirim olarak gösterilebilecek olay. [sessionId] her zaman ana (kullanıcının gördüğü) oturumdur. */
sealed interface ChatAlert {
    val sessionId: String

    /** Uzun süren iş bitti ([failed]: hata ile). */
    data class TaskFinished(
        override val sessionId: String,
        val durationMillis: Long,
        val failed: Boolean,
        val message: String? = null,
    ) : ChatAlert

    /** Yapay zekâ bir soru soruyor. [text] ilk sorunun metni (yoksa başlık). */
    data class Question(override val sessionId: String, val formId: String, val text: String) : ChatAlert

    /** Yapay zekâ bir işlem için izin istiyor. */
    data class Permission(
        override val sessionId: String,
        val permissionId: String,
        val action: String,
        val resource: String?,
    ) : ChatAlert
}

/**
 * Olay akışından bildirim gerektiren anları çıkarır. SAF (Android'e bağımlı değil) ve durum tutar:
 * oturumların ne zamandan beri çalıştığını izler. Tek bir coroutine'den çağrılmalıdır.
 *
 * - İş bitti: oturum en az [minTaskMillis] çalıştıktan sonra boşa (IDLE) ya da hataya (FAILED) düşerse.
 *   Kullanıcının durdurduğu iş (INTERRUPTED) bildirilmez. Alt ajan oturumları bildirilmez (ana oturum zaten biter).
 * - Soru / izin: her biri bir kez (alt ajandan gelse de ana oturum adına).
 */
class ChatAlertDetector(private val minTaskMillis: Long = DEFAULT_MIN_TASK_MILLIS) {

    private val busySince = HashMap<String, Long>()
    private val seen = LinkedHashSet<String>()

    fun onEvents(
        events: List<GenCodeEvent>,
        nowMillis: Long,
        isChild: (String) -> Boolean,
        rootOf: (String) -> String,
    ): List<ChatAlert> {
        val out = ArrayList<ChatAlert>()
        for (e in events) {
            when (e) {
                is GenCodeEvent.SessionState -> {
                    if (isChild(e.sessionId)) continue
                    when (e.state) {
                        SessionRunState.BUSY, SessionRunState.RETRYING -> busySince.putIfAbsent(e.sessionId, nowMillis)
                        SessionRunState.IDLE, SessionRunState.FAILED -> {
                            val start = busySince.remove(e.sessionId) ?: continue
                            val took = nowMillis - start
                            val failed = e.state == SessionRunState.FAILED
                            if (took >= minTaskMillis || failed) {
                                out += ChatAlert.TaskFinished(e.sessionId, took, failed, e.message)
                            }
                        }
                        SessionRunState.INTERRUPTED -> busySince.remove(e.sessionId)
                    }
                }
                // İçerik akıyorsa oturum çalışıyordur (durum olayı kaçmış olabilir).
                is GenCodeEvent.TextDelta, is GenCodeEvent.ToolStarted, is GenCodeEvent.ToolCalled ->
                    e.sessionId?.takeUnless(isChild)?.let { busySince.putIfAbsent(it, nowMillis) }
                is GenCodeEvent.FormAsked -> if (firstTime("form:${e.formId}")) {
                    val text = e.fields.firstNotNullOfOrNull { f -> (f.title ?: f.description)?.takeIf { it.isNotBlank() } }
                        ?: e.title.ifBlank { null }
                        ?: ""
                    out += ChatAlert.Question(rootOf(e.sessionId), e.formId, text)
                }
                is GenCodeEvent.PermissionAsked -> if (firstTime("perm:${e.permissionId}")) {
                    out += ChatAlert.Permission(rootOf(e.sessionId), e.permissionId, e.action, e.resources.firstOrNull())
                }
                else -> Unit
            }
        }
        return out
    }

    /** Bağlantı kopup yeniden kurulunca: kaçmış bitiş olayları yüzünden yanlış süre hesaplanmasın. */
    fun reset() = busySince.clear()

    private fun firstTime(key: String): Boolean {
        if (!seen.add(key)) return false
        if (seen.size > MAX_SEEN) seen.remove(seen.first())
        return true
    }

    companion object {
        const val DEFAULT_MIN_TASK_MILLIS = 30_000L
        private const val MAX_SEEN = 512
    }
}
