package com.gencode.app.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Modeller ekranı ve sağlayıcı geçişi (failover) için ortak modeller (`/api/models...`).
 *
 * GenCode API anahtarı TUTMAZ: anahtarlar OpenCode'un kendi yapılandırmasında / kimlik deposunda durur
 * (`/connect`, `opencode.json` → `providers`). GenCode yalnızca hangi sağlayıcı/modelin, hangi sırayla
 * kullanılacağını yönetir.
 *
 * Geçiş FARKLI sağlayıcılar arasında yapılır. Aynı sağlayıcıda birden çok hesap döndürmek sağlayıcıların
 * kullanım şartlarına aykırıdır; GenCode bunu desteklemez (her sağlayıcı kimliği tek bir hesaptır).
 */

/** Öncelik listesindeki bir satır: "sağlayıcı/model". [label] arayüzde gösterilecek isteğe bağlı ad. */
@Serializable
data class ModelEntry(
    val providerId: String,
    val modelId: String,
    val variant: String? = null,
    val label: String? = null,
) {
    /** OpenCode'a gönderilecek model başvurusu. */
    val ref: ModelRef get() = ModelRef(providerId, modelId, variant)

    /** Satırın kimliği (sıra ve eşleştirme için): `sağlayıcı/model` ya da `sağlayıcı/model#varyant`. */
    val key: String get() = "$providerId/$modelId" + (variant?.let { "#$it" } ?: "")

    fun sameModel(other: ModelEntry): Boolean = key == other.key
}

/** Satırın durumu: [ACTIVE] şu an yönergelerde kullanılan, [READY] sırada bekleyen, [EXHAUSTED] kotası dolu. */
@Serializable
enum class ModelStatus {
    @SerialName("active") ACTIVE,
    @SerialName("ready") READY,
    @SerialName("exhausted") EXHAUSTED,
}

@Serializable
data class ModelEntryState(
    val entry: ModelEntry,
    val status: ModelStatus,
    /** Sağlayıcının okunur adı (ör. "Gemini"). */
    val providerName: String,
    /** [ModelStatus.EXHAUSTED] ise sağlayıcının yeniden açılacağı zaman (epoch ms). */
    val reopensAtMillis: Long? = null,
    /** Dolu işaretlenmesine yol açan hatanın metni. */
    val lastError: String? = null,
)

/** OpenCode'da tanımlı ve kullanılabilir bir model (listeye eklemek için seçenek). */
@Serializable
data class AvailableModel(
    val providerId: String,
    val modelId: String,
    val name: String? = null,
    val providerName: String? = null,
)

/** `GET /api/models` yanıtı. */
@Serializable
data class ModelsResponse(
    /** Öncelik sırasıyla liste. */
    val entries: List<ModelEntryState>,
    /** Şu an kullanılan model; liste boşsa ya da hepsi doluysa null. */
    val active: ModelEntry? = null,
    /** Listedeki tüm sağlayıcılar dolu. */
    val allExhausted: Boolean = false,
    /** Hepsi doluysa en erken açılacak sağlayıcının zamanı (epoch ms). */
    val earliestReopenAtMillis: Long? = null,
    /** Hatada bekleme süresi yoksa dolu sağlayıcı bu saatte (sunucunun saat diliminde) yeniden açılır. */
    val resetHour: Int = DEFAULT_RESET_HOUR,
    /** OpenCode'un bildiği modeller (eklemek için). OpenCode'a ulaşılamazsa boş, nedeni [availableError]. */
    val available: List<AvailableModel> = emptyList(),
    val availableError: String? = null,
) {
    companion object {
        const val DEFAULT_RESET_HOUR = 3
    }
}

/** `PUT /api/models/order`: listenin tamamı (ekleme, çıkarma ve sıralama tek istekte). */
@Serializable
data class ModelOrderRequest(
    val entries: List<ModelEntry>,
    /** Doluysa günlük kota sıfırlama saati de değişir (0–23). */
    val resetHour: Int? = null,
)

/** `POST /api/models/active`: elle aktif yap. Sağlayıcı doluysa dolu işareti kaldırılır. */
@Serializable
data class SetActiveModelRequest(
    val providerId: String,
    val modelId: String,
    val variant: String? = null,
)
