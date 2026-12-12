package com.gencode.app.client.models.data

import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelEntryState
import com.gencode.app.core.api.ModelStatus

/** Modeller ekranının Android'siz, birim testle sınanan liste işlemleri. */
object ModelsLogic {

    /** Sürükle-bırak: [from] konumundaki satırı [to] konumuna taşır. Geçersiz konumda liste değişmez. */
    fun <T> move(list: List<T>, from: Int, to: Int): List<T> {
        if (from !in list.indices || to !in list.indices || from == to) return list
        return list.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Listeye ekler; aynı model zaten varsa liste değişmez. */
    fun add(entries: List<ModelEntry>, entry: ModelEntry): List<ModelEntry> =
        if (entries.any { it.sameModel(entry) }) entries else entries + entry

    fun remove(entries: List<ModelEntry>, entry: ModelEntry): List<ModelEntry> = entries.filterNot { it.sameModel(entry) }

    /**
     * Eklenebilecek modeller: listede olmayanlar, sağlayıcı adına sonra model adına göre sıralı.
     * [query] boş değilse sağlayıcı / model kimliği ya da adında geçenler.
     */
    fun addable(available: List<AvailableModel>, current: List<ModelEntry>, query: String): List<AvailableModel> {
        val keys = current.mapTo(HashSet()) { "${it.providerId}/${it.modelId}" }
        val q = query.trim()
        return available
            .filter { "${it.providerId}/${it.modelId}" !in keys }
            .filter {
                q.isEmpty() || listOfNotNull(it.providerId, it.modelId, it.name, it.providerName)
                    .any { s -> s.contains(q, ignoreCase = true) }
            }
            .sortedWith(compareBy({ (it.providerName ?: it.providerId).lowercase() }, { (it.name ?: it.modelId).lowercase() }))
    }

    /** Elle yazılan "sağlayıcı/model" metnini çözer (ör. `openrouter/meta-llama/llama-4:free`). Geçersizse null. */
    fun parseManual(text: String): ModelEntry? {
        val t = text.trim()
        val slash = t.indexOf('/')
        if (slash <= 0 || slash == t.lastIndex) return null
        val provider = t.substring(0, slash)
        val rest = t.substring(slash + 1)
        val hash = rest.lastIndexOf('#')
        val model = if (hash > 0) rest.substring(0, hash) else rest
        val variant = if (hash > 0) rest.substring(hash + 1).ifBlank { null } else null
        if (provider.any { it.isWhitespace() } || model.isBlank() || model.any { it.isWhitespace() }) return null
        return ModelEntry(provider, model, variant)
    }

    /** Aynı sağlayıcıdan listede kaç satır var (uyarı için: hesap DÖNDÜRÜLMEZ, sağlayıcı birlikte dolar). */
    fun sameProviderCount(rows: List<ModelEntryState>, providerId: String): Int = rows.count { it.entry.providerId == providerId }

    fun activeRow(rows: List<ModelEntryState>): ModelEntryState? = rows.firstOrNull { it.status == ModelStatus.ACTIVE }
}
