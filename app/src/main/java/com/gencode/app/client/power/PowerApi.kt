package com.gencode.app.client.power

import com.gencode.app.client.chat.data.ChatApi
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.PowerResponse
import kotlinx.serialization.json.JsonObject

/** Tabletteki sunucuyu uzaktan durdur / başlat (`/api/power...`). Tailscale'e dokunmaz. */
class PowerApi(private val api: ChatApi) {
    suspend fun state(ep: ChatEndpoint): PowerResponse = api.get(ep, ApiPaths.POWER, PowerResponse.serializer())

    suspend fun stop(ep: ChatEndpoint): PowerResponse = post(ep, ApiPaths.POWER_STOP)

    suspend fun start(ep: ChatEndpoint): PowerResponse = post(ep, ApiPaths.POWER_START)

    /** OpenCode'u kapatıp yeniden açar (çökmüş/takılmışsa tek dokunuşla kurtarmak için). */
    suspend fun restart(ep: ChatEndpoint): PowerResponse = post(ep, ApiPaths.POWER_RESTART)

    private suspend fun post(ep: ChatEndpoint, path: String): PowerResponse =
        api.post(ep, path, JsonObject.serializer(), JsonObject(emptyMap()), PowerResponse.serializer())
}
