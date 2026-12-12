package com.gencode.app.server.proxy

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.SessionRunState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * OpenCode v2 olay zarfını (`{id, type, data, ...}`) GenCode olaylarına çevirir.
 *
 * Olay adları ve alanlar OpenCode deposundaki `packages/protocol/openapi.json` (şema `V2Event`)
 * dosyasından alınmıştır. Çeviri toleranslıdır: bilinmeyen tür ya da eksik zorunlu alan olayı sessizce
 * düşürür, asla istisna fırlatmaz — OpenCode yeni olay eklerse akış bozulmaz.
 *
 * Durum tutar (araç adı eşlemesi) ve iş parçacığı güvenli DEĞİLDİR: her upstream bağlantısı için ayrı
 * örnek oluşturun ve tek bir coroutine'den çağırın.
 */
class OpenCodeEventTranslator(private val maxTrackedTools: Int = 2_048) {

    /** araç çağrı kimliği → araç adı. `session.tool.called/success/failed` olayları adı taşımaz. */
    private val toolNames = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > maxTrackedTools
    }

    fun translate(raw: String): List<GenCodeEvent> {
        val root = try {
            GenCodeJson.instance.parseToJsonElement(raw) as? JsonObject
        } catch (_: IllegalArgumentException) { // SerializationException'ın üst sınıfı
            null
        } ?: return emptyList()
        val type = root.str("type") ?: return emptyList()
        val data = root.obj("data") ?: JsonObject(emptyMap())
        return try {
            map(type, data)
        } catch (_: RuntimeException) {
            emptyList() // beklenmedik şekil: olayı düşür, akışı sürdür
        }
    }

    private fun map(type: String, d: JsonObject): List<GenCodeEvent> {
        val sid = d.str("sessionID")
        return when (type) {
            "session.created" -> {
                sid ?: return emptyList()
                one(GenCodeEvent.SessionCreated(sid, d.str("title"), d.obj("location")?.str("directory"), d.str("parentID")))
            }
            "session.renamed" -> {
                sid ?: return emptyList()
                one(GenCodeEvent.SessionRenamed(sid, d.str("title") ?: return emptyList()))
            }
            "session.deleted" -> sid?.let { one(GenCodeEvent.SessionDeleted(it)) } ?: emptyList()

            "session.execution.started" -> sid?.let { one(state(it, SessionRunState.BUSY)) } ?: emptyList()
            "session.execution.succeeded" -> sid?.let { one(state(it, SessionRunState.IDLE)) } ?: emptyList()
            "session.execution.interrupted" ->
                sid?.let { one(state(it, SessionRunState.INTERRUPTED, message = d.str("reason"))) } ?: emptyList()
            "session.execution.failed" -> {
                sid ?: return emptyList()
                val err = d.obj("error")
                listOf(
                    GenCodeEvent.SessionState(
                        sessionId = sid,
                        state = SessionRunState.FAILED,
                        message = err?.str("message"),
                        errorKind = err?.str("type"),
                        errorStatus = err?.int("status"),
                        retryAfterMs = err?.long("retryAfterMs"),
                    ),
                    errorEvent(sid, null, err),
                )
            }
            "session.retry.scheduled" -> {
                sid ?: return emptyList()
                one(
                    GenCodeEvent.SessionState(
                        sessionId = sid,
                        state = SessionRunState.RETRYING,
                        message = d.obj("error")?.str("message"),
                        attempt = d.int("attempt"),
                        retryAtMillis = d.long("at"),
                        errorKind = d.obj("error")?.str("type"),
                        errorStatus = d.obj("error")?.int("status"),
                        retryAfterMs = d.obj("error")?.long("retryAfterMs"),
                        messageId = d.str("assistantMessageID"),
                    ),
                )
            }
            "session.usage.updated" -> {
                sid ?: return emptyList()
                one(GenCodeEvent.UsageUpdated(sid, d.double("cost"), d.obj("tokens")?.let(OpenCodeMapper::tokens)))
            }
            "session.step.failed" -> {
                sid ?: return emptyList()
                one(errorEvent(sid, d.str("assistantMessageID"), d.obj("error")))
            }

            "session.text.delta" -> part(d) { s, m, o -> GenCodeEvent.TextDelta(s, m, o, d.str("delta") ?: "") }
            "session.text.ended" -> part(d) { s, m, o -> GenCodeEvent.TextEnd(s, m, o, d.str("text") ?: "") }
            "session.reasoning.delta" -> part(d) { s, m, o -> GenCodeEvent.ReasoningDelta(s, m, o, d.str("delta") ?: "") }
            "session.reasoning.ended" -> part(d) { s, m, o -> GenCodeEvent.ReasoningEnd(s, m, o, d.str("text") ?: "") }

            "session.tool.input.started" -> {
                val tid = d.str("id") ?: return emptyList()
                val name = d.str("name") ?: return emptyList()
                toolNames[tid] = name
                val mid = d.str("assistantMessageID") ?: return emptyList()
                sid?.let { one(GenCodeEvent.ToolStarted(it, mid, tid, name)) } ?: emptyList()
            }
            "session.tool.called" -> tool(d) { s, m, t ->
                GenCodeEvent.ToolCalled(s, m, t, toolNames[t], d.obj("input") ?: JsonObject(emptyMap()))
            }
            "session.tool.progress" -> tool(d) { s, m, t ->
                GenCodeEvent.ToolProgress(s, m, t, toolNames[t], d.obj("metadata") ?: JsonObject(emptyMap()))
            }
            "session.tool.success" -> tool(d) { s, m, t ->
                val (text, truncated) = renderToolContent(d["content"] as? JsonArray)
                GenCodeEvent.ToolFinished(s, m, t, toolNames[t], success = true, output = text, outputTruncated = truncated)
            }
            "session.tool.failed" -> tool(d) { s, m, t ->
                val (text, truncated) = renderToolContent(d["content"] as? JsonArray)
                GenCodeEvent.ToolFinished(
                    s, m, t, toolNames[t], success = false,
                    output = text, outputTruncated = truncated,
                    error = d.obj("error")?.str("message") ?: "Araç başarısız oldu",
                )
            }

            "permission.asked" -> {
                val pid = d.str("id") ?: return emptyList()
                sid ?: return emptyList()
                one(
                    GenCodeEvent.PermissionAsked(
                        permissionId = pid,
                        sessionId = sid,
                        action = d.str("action") ?: "unknown",
                        resources = (d["resources"] as? JsonArray)
                            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                            ?: emptyList(),
                        message = d.str("message"),
                        metadata = d.obj("metadata"),
                    ),
                )
            }
            "permission.replied" -> {
                val pid = d.str("requestID") ?: return emptyList()
                sid ?: return emptyList()
                val decision = parseDecision(d.str("reply")) ?: return emptyList()
                one(GenCodeEvent.PermissionReplied(pid, sid, decision))
            }

            "form.created" -> d.obj("form")?.let(OpenCodeForms::asked)?.let(::one) ?: emptyList()
            "form.replied" -> {
                val fid = d.str("id") ?: return emptyList()
                sid ?: return emptyList()
                one(GenCodeEvent.FormReplied(fid, sid, d.obj("answer")))
            }
            "form.cancelled" -> {
                val fid = d.str("id") ?: return emptyList()
                sid ?: return emptyList()
                one(GenCodeEvent.FormCancelled(fid, sid))
            }
            else -> emptyList()
        }
    }

    private fun one(e: GenCodeEvent): List<GenCodeEvent> = listOf(e)

    /** `Session.StructuredError` ({type, message, status?, retryAfterMs?, response?}) → [GenCodeEvent.Error]. */
    private fun errorEvent(sid: String, messageId: String?, err: JsonObject?) = GenCodeEvent.Error(
        sessionId = sid,
        messageId = messageId,
        kind = err?.str("type") ?: "unknown",
        message = err?.str("message") ?: "Bilinmeyen hata",
        status = err?.int("status"),
        retryAfterMs = err?.long("retryAfterMs"),
    )

    private fun state(sid: String, s: SessionRunState, message: String? = null) =
        GenCodeEvent.SessionState(sessionId = sid, state = s, message = message)

    private inline fun part(d: JsonObject, build: (String, String, Int) -> GenCodeEvent): List<GenCodeEvent> {
        val sid = d.str("sessionID") ?: return emptyList()
        val mid = d.str("assistantMessageID") ?: return emptyList()
        val ordinal = d.int("ordinal") ?: 0
        return listOf(build(sid, mid, ordinal))
    }

    private inline fun tool(d: JsonObject, build: (String, String, String) -> GenCodeEvent): List<GenCodeEvent> {
        val sid = d.str("sessionID") ?: return emptyList()
        val mid = d.str("assistantMessageID") ?: return emptyList()
        val tid = d.str("id") ?: return emptyList()
        return listOf(build(sid, mid, tid))
    }

    companion object {
        fun parseDecision(raw: String?): PermissionDecision? = when (raw) {
            "once" -> PermissionDecision.ONCE
            "always" -> PermissionDecision.ALWAYS
            "reject" -> PermissionDecision.REJECT
            else -> null
        }
    }
}

/** `Tool.Content[]` (metin ya da dosya) → tek metin; çok uzunsa kısaltılır. Geçmiş çevirisi de kullanır. */
internal fun renderToolContent(content: JsonArray?): Pair<String?, Boolean> {
    if (content == null || content.isEmpty()) return null to false
    val text = content.mapNotNull { item ->
        val o = item as? JsonObject ?: return@mapNotNull null
        when (o.str("type")) {
            "text" -> o.str("text")
            "file" -> "[dosya: ${o.str("name") ?: o.str("uri") ?: "?"} (${o.str("mime") ?: "?"})]"
            else -> null
        }
    }.joinToString("\n")
    val max = GenCodeEvent.ToolFinished.MAX_OUTPUT_CHARS
    return if (text.length > max) text.take(max) to true else text to false
}

/** OpenCode `Form.Info` / `Form.Detail` → [GenCodeEvent.FormAsked]. Hem olay hem bekleyen-form listesi kullanır. */
internal object OpenCodeForms {
    fun asked(o: JsonObject): GenCodeEvent.FormAsked? {
        val id = o.str("id") ?: return null
        val sid = o.str("sessionID") ?: return null
        val fields = (o["fields"] as? JsonArray)?.mapNotNull { f ->
            try {
                GenCodeJson.instance.decodeFromJsonElement(com.gencode.app.core.api.FormField.serializer(), f)
            } catch (_: IllegalArgumentException) {
                null // tanınmayan alan türü: o alanı atla
            }
        } ?: emptyList()
        return GenCodeEvent.FormAsked(id, sid, o.str("title") ?: "", fields, o.obj("metadata"))
    }
}

// ---- JSON yardımcıları (iç) -------------------------------------------------------------------

internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

internal fun JsonObject.long(key: String): Long? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.longOrNull ?: p.doubleOrNull?.toLong()
}

internal fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
