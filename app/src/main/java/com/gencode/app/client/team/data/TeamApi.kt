package com.gencode.app.client.team.data

import com.gencode.app.client.chat.data.ChatApi
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.TeamConfig
import com.gencode.app.core.api.TeamStartRequest
import com.gencode.app.core.api.TeamStatus

/** Ekip ekranının uçları (`/api/team...`). HTTP ayrıntıları ve hata çevirisi [ChatApi]'dedir. */
class TeamApi(private val api: ChatApi) {

    suspend fun status(ep: ChatEndpoint): TeamStatus = api.get(ep, ApiPaths.TEAM, TeamStatus.serializer())

    suspend fun save(ep: ChatEndpoint, config: TeamConfig): TeamStatus =
        api.put(ep, ApiPaths.TEAM, TeamConfig.serializer(), config, TeamStatus.serializer())

    /** Ayarı da birlikte gönderir: ekranda düzenlenen ekip kaydedilip hemen başlatılır. */
    suspend fun start(ep: ChatEndpoint, prompt: String, config: TeamConfig): TeamStatus =
        api.post(ep, ApiPaths.TEAM_START, TeamStartRequest.serializer(), TeamStartRequest(prompt, config), TeamStatus.serializer())

    suspend fun stop(ep: ChatEndpoint): TeamStatus = api.postEmpty(ep, ApiPaths.TEAM_STOP, TeamStatus.serializer())
}
