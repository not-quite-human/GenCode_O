package com.gencode.app.server.api

import com.gencode.app.server.termux.TermuxBridge
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * OpenCode'dan /status için bilgi toplar.
 *
 * VARSAYIM (cihazda doğrulanmalı): aktif model, OpenCode'un `GET /config` yanıtındaki üst düzey
 * `model` alanından ("sağlayıcı/model") okunur. Okunamazsa null döner; /status bu yüzden asla
 * hata vermez. Kesin model uçları "Modeller" ekranı adımında netleştirilecek.
 */
class OpenCodeInfo(private val bridge: TermuxBridge) {

    suspend fun snapshot(): OpenCodeSnapshot {
        val running = bridge.isOpenCodeRunning()
        return OpenCodeSnapshot(running, if (running) fetchActiveModel() else null)
    }

    private suspend fun fetchActiveModel(): String? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val c = bridge.config
            conn = (URL(c.baseUrl + "/config").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1_500
                readTimeout = 2_000
                requestMethod = "GET"
                c.password?.takeIf { it.isNotEmpty() }?.let {
                    val basic = Base64.getEncoder().encodeToString("opencode:$it".toByteArray())
                    setRequestProperty("Authorization", "Basic $basic")
                }
            }
            if (conn.responseCode !in 200..299) return@withContext null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val model = Json.parseToJsonElement(body).jsonObject["model"]
            (model as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
