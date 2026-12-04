package com.gencode.app.server.proxy

/**
 * Server-Sent Events satırlarından `data` yüklerini çıkaran küçük ayrıştırıcı (WHATWG SSE kuralları).
 * OpenCode yalnızca `data: <json>` satırları ve `: heartbeat` yorumları gönderir; `event:`/`id:`/`retry:`
 * alanları görmezden gelinir. Durum tutar: her bağlantı için ayrı örnek kullanın.
 */
class SseDataParser {
    private val data = StringBuilder()
    private var hasData = false

    /** Bir satır besler (satır sonu karakteri olmadan). Olay tamamlandıysa `data` yükünü, değilse null döndürür. */
    fun feed(line: String): String? {
        if (line.isEmpty()) {
            if (!hasData) return null
            val out = data.toString()
            data.setLength(0)
            hasData = false
            return out
        }
        if (line.startsWith(":")) return null // yorum / heartbeat
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        if (field != "data") return null
        var value = if (colon < 0) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        if (hasData) data.append('\n')
        data.append(value)
        hasData = true
        return null
    }
}
