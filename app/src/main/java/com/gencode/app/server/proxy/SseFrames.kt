package com.gencode.app.server.proxy

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** SSE çerçevelerini üretir. Biçim: ktor-samples `sse` örneğindeki `respondSse` ile aynıdır (id / event / data). */
object SseFrames {
    /** Kuyruk/ara sunucuların boşta bağlantıyı kesmemesi için periyodik yorum çerçevesi. */
    const val HEARTBEAT: String = ": ping\n\n"

    /** [seq] > 0 ise `id:` satırı eklenir. `data` her zaman tek satırlık JSON'dur. */
    fun event(seq: Long, event: GenCodeEvent): String {
        val json = GenCodeJson.instance.encodeToJsonElement(GenCodeEvent.serializer(), event).jsonObject
        val type = json["type"]?.jsonPrimitive?.content ?: "message"
        return buildString {
            if (seq > 0) append("id: ").append(seq).append('\n')
            append("event: ").append(type).append('\n')
            append("data: ").append(GenCodeJson.instance.encodeToString(JsonObject.serializer(), json)).append("\n\n")
        }
    }
}
