package com.gencode.app.server.team

import com.gencode.app.core.api.TeamConfig

/**
 * Ekip ayarının saklandığı yer. Yalnızca ayar kalıcıdır; çalışma durumu bellektedir (servis yeniden başlarsa
 * ekip durmuş sayılır). Android'de [DataStoreTeamStore], testlerde [InMemoryTeamStore].
 */
interface TeamStore {
    suspend fun load(): TeamConfig
    suspend fun save(config: TeamConfig)
}

class InMemoryTeamStore(initial: TeamConfig = TeamConfig()) : TeamStore {
    @Volatile var config: TeamConfig = initial
        private set
    var saves = 0
        private set

    override suspend fun load() = config

    override suspend fun save(config: TeamConfig) {
        this.config = config
        saves++
    }
}
