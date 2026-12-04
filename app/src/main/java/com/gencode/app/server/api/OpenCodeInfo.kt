package com.gencode.app.server.api

import com.gencode.app.server.termux.TermuxBridge
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * OpenCode'dan /status için bilgi toplar.
 *
 * Aktif model, OpenCode v2 API'sinin `GET /api/model/default` yanıtından (`{data: {providerID, modelID, ...} | null}`)
 * okunur (kaynak: opencode `packages/protocol/openapi.json`). Okunamazsa null döner; /status bu yüzden asla hata vermez.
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
            conn = (URL(c.baseUrl + "/api/model/default").openConnection() as HttpURLConnection).apply {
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
            val data = Json.parseToJsonElement(body).jsonObject["data"] as? JsonObject ?: return@withContext null
            val provider = (data["providerID"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val model = (data["modelID"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (provider.isNullOrBlank() || model.isNullOrBlank()) null else "$provider/$model"
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
