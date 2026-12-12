package com.gencode.app.server.models

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.gencode.app.core.api.GenCodeJson
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException

/**
 * DataStore (Preferences) üzerinde tek bir JSON anahtarı olarak saklar (`provider_state`).
 * Uygulamanın ayar dosyasıyla aynı DataStore örneği kullanılır (`gencode_settings`).
 */
class DataStoreProviderStore(private val dataStore: DataStore<Preferences>) : ProviderStore {

    override suspend fun load(): ProviderState {
        val prefs = dataStore.data.catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }.first()
        val raw = prefs[KEY] ?: return ProviderState()
        return try {
            GenCodeJson.instance.decodeFromString(ProviderState.serializer(), raw)
        } catch (_: SerializationException) {
            ProviderState() // bozuk kayıt: boş listeyle başla
        } catch (_: IllegalArgumentException) {
            ProviderState()
        }
    }

    override suspend fun save(state: ProviderState) {
        val raw = GenCodeJson.instance.encodeToString(ProviderState.serializer(), state)
        dataStore.edit { it[KEY] = raw }
    }

    private companion object {
        val KEY = stringPreferencesKey("provider_state")
    }
}
