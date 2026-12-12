package com.gencode.app.server.team

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.TeamConfig
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException

/**
 * DataStore (Preferences) üzerinde tek bir JSON anahtarı olarak saklar (`team_config`).
 * Sağlayıcı geçişindeki [com.gencode.app.server.models.DataStoreProviderStore] ile aynı yapı ve aynı DataStore.
 */
class DataStoreTeamStore(private val dataStore: DataStore<Preferences>) : TeamStore {

    override suspend fun load(): TeamConfig {
        val prefs = dataStore.data.catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }.first()
        val raw = prefs[KEY] ?: return TeamConfig()
        return try {
            GenCodeJson.instance.decodeFromString(TeamConfig.serializer(), raw)
        } catch (_: SerializationException) {
            TeamConfig() // bozuk kayıt: boş ekiple başla
        } catch (_: IllegalArgumentException) {
            TeamConfig()
        }
    }

    override suspend fun save(config: TeamConfig) {
        val raw = GenCodeJson.instance.encodeToString(TeamConfig.serializer(), config)
        dataStore.edit { it[KEY] = raw }
    }

    private companion object {
        val KEY = stringPreferencesKey("team_config")
    }
}
