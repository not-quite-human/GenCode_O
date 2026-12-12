package com.gencode.app.client.chat.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Oturum grupları: grup adı → oturum kimlikleri. Yalnızca cihazda (SharedPreferences) tutulur. */
class SessionGroupStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("session_groups", Context.MODE_PRIVATE)
    private val serializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

    private val _groups = MutableStateFlow(load())
    val groups: StateFlow<Map<String, List<String>>> = _groups

    private fun load(): Map<String, List<String>> = try {
        prefs.getString(KEY, null)?.let { Json.decodeFromString(serializer, it) } ?: emptyMap()
    } catch (_: Exception) {
        emptyMap()
    }

    private fun save(map: Map<String, List<String>>) {
        _groups.value = map
        prefs.edit().putString(KEY, Json.encodeToString(serializer, map)).apply()
    }

    fun createGroup(name: String) {
        val n = name.trim()
        if (n.isEmpty() || _groups.value.containsKey(n)) return
        save(_groups.value + (n to emptyList()))
    }

    fun deleteGroup(name: String) = save(_groups.value - name)

    /** Oturumu [group] grubuna taşır; null ise tüm gruplardan çıkarır. */
    fun assign(sessionId: String, group: String?) {
        val cleaned = _groups.value.mapValues { (_, ids) -> ids.filterNot { it == sessionId } }
        save(if (group != null && cleaned.containsKey(group)) cleaned + (group to (cleaned.getValue(group) + sessionId)) else cleaned)
    }

    fun forget(sessionId: String) = assign(sessionId, null)

    private companion object {
        const val KEY = "groups"
    }
}
