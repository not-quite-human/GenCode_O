package com.gencode.app.server.models

import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelsResponse
import kotlinx.serialization.Serializable

/** Bir sağlayıcının "dolu" kaydı: [untilMillis] anına kadar kullanılmaz. */
@Serializable
data class Exhaustion(
    val untilMillis: Long,
    /** [QuotaKind.wire] değeri. */
    val reason: String,
    val message: String? = null,
)

/**
 * Sağlayıcı geçişinin kalıcı durumu. Uygulama / servis yeniden başlasa da sıra ve "dolu" işaretleri korunur.
 */
@Serializable
data class ProviderState(
    /** Öncelik sırası (ilk satır en öncelikli). */
    val entries: List<ModelEntry> = emptyList(),
    /** sağlayıcı kimliği → dolu kaydı. Süresi geçen kayıtlar okunurken yok sayılır. */
    val exhausted: Map<String, Exhaustion> = emptyMap(),
    /** Elle aktif yapılan model; dolana ya da listeden çıkana kadar sıradan önce gelir. */
    val pinned: ModelEntry? = null,
    /** Hatada bekleme süresi yoksa dolu sağlayıcının açılacağı saat (0–23, sunucunun saat dilimi). */
    val resetHour: Int = ModelsResponse.DEFAULT_RESET_HOUR,
)

/** [ProviderState]'in saklandığı yer. Android'de [DataStoreProviderStore], testlerde [InMemoryProviderStore]. */
interface ProviderStore {
    suspend fun load(): ProviderState
    suspend fun save(state: ProviderState)
}

class InMemoryProviderStore(initial: ProviderState = ProviderState()) : ProviderStore {
    @Volatile var state: ProviderState = initial
        private set
    var saves = 0
        private set

    override suspend fun load() = state

    override suspend fun save(state: ProviderState) {
        this.state = state
        saves++
    }
}
