package com.gencode.app.server.proxy

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.HistoryEntry
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * OpenCode `Session.Message.Info[]` (`GET /api/session/{id}/message`) → GenCode geçmiş kayıtları.
 *
 * Asistan mesajının içeriği, canlı akışta aynı mesaj için gelecek olaylara çevrilir; anahtarlar böylece
 * canlı akışla aynı olur (ör. metin parçası `t:{mesaj}:{sıra}`). OpenCode metin ve düşünce parçalarını mesaj içinde
 * AYRI sayaçlarla numaralandırır (`ordinal`), burada da öyle sayılır.
 *
 * Toleranslıdır: tanınmayan mesaj türü ya da bozuk kayıt atlanır, istisna fırlatılmaz.
 */
internal object OpenCodeHistory {

    /**
     * [messages] OpenCode'un `order=desc` sayfasıdır (en yeni önce); sonuç `time.created`'a göre eskiden yeniye
     * sıralanır (aynı zamanlılarda OpenCode'un sırası korunur).
     */
    fun entries(sessionId: String, messages: JsonArray): List<HistoryEntry> {
        val sorted = messages.mapNotNull { it as? JsonObject }
            .asReversed()
            .sortedBy { it.obj("time")?.long("created") ?: 0L }
        val out = ArrayList<HistoryEntry>()
        for (m in sorted) {
            try {
                message(sessionId, m, out)
            } catch (_: RuntimeException) {
                // beklenmedik şekil: bu mesajı atla
            }
        }
        return out
    }

    private fun message(sid: String, m: JsonObject, out: MutableList<HistoryEntry>) {
        val id = m.str("id") ?: return
        when (m.str("type")) {
            "user" -> {
                val text = m.str("text") ?: return
                out += HistoryEntry.User(id, text, m.obj("time")?.long("created") ?: 0)
            }
            "assistant" -> assistant(sid, id, m, out)
            else -> Unit // model/ajan değişimi, kabuk, sıkıştırma vb. şimdilik gösterilmiyor
        }
    }

    private fun assistant(sid: String, mid: String, m: JsonObject, out: MutableList<HistoryEntry>) {
        var textOrdinal = 0
        var reasoningOrdinal = 0
        val content = m["content"] as? JsonArray ?: JsonArray(emptyList())
        for (item in content) {
            val c = item as? JsonObject ?: continue
            when (c.str("type")) {
                "text" -> out += ev(GenCodeEvent.TextEnd(sid, mid, textOrdinal++, c.str("text") ?: ""))
                "reasoning" -> out += ev(GenCodeEvent.ReasoningEnd(sid, mid, reasoningOrdinal++, c.str("text") ?: ""))
                "tool" -> tool(sid, mid, c, out)
            }
        }
        m.obj("error")?.let { err ->
            out += ev(
                GenCodeEvent.Error(
                    sessionId = sid,
                    messageId = mid,
                    kind = err.str("type") ?: "unknown",
                    message = err.str("message") ?: "Bilinmeyen hata",
                    status = err.int("status"),
                    retryAfterMs = err.long("retryAfterMs"),
                ),
            )
        }
    }

    private fun tool(sid: String, mid: String, c: JsonObject, out: MutableList<HistoryEntry>) {
        val tid = c.str("id") ?: return
        val name = c.str("name")
        val state = c.obj("state") ?: JsonObject(emptyMap())
        val input = state.obj("input") ?: JsonObject(emptyMap())
        when (state.str("status")) {
            "completed" -> {
                out += ev(GenCodeEvent.ToolCalled(sid, mid, tid, name, input))
                val (text, truncated) = renderToolContent(state["content"] as? JsonArray)
                out += ev(GenCodeEvent.ToolFinished(sid, mid, tid, name, success = true, output = text, outputTruncated = truncated))
            }
            "error" -> {
                out += ev(GenCodeEvent.ToolCalled(sid, mid, tid, name, input))
                val (text, truncated) = renderToolContent(state["content"] as? JsonArray)
                out += ev(
                    GenCodeEvent.ToolFinished(
                        sid, mid, tid, name, success = false, output = text, outputTruncated = truncated,
                        error = state.obj("error")?.str("message") ?: "Araç başarısız oldu",
                    ),
                )
            }
            "running" -> out += ev(GenCodeEvent.ToolCalled(sid, mid, tid, name, input))
            else -> out += ev(GenCodeEvent.ToolStarted(sid, mid, tid, name ?: "tool"))
        }
    }

    private fun ev(e: GenCodeEvent) = HistoryEntry.Event(e)
}
