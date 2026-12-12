package com.gencode.app.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Ekip (oturumlar arası aktarım) için ortak modeller (`/api/team...`).
 *
 * Bir ekip sıralı OpenCode oturumlarından oluşur. Sunucudaki aktarım motoru ilk üyeye başlangıç yönergesini
 * gönderir; bir üye cevabını bitirince (oturum `idle`) son asistan mesajı sıradaki üyeye yönerge olarak gider.
 * Sonuncudan sonra yeniden ilk üyeye dönülür. Döngü sınırına ya da bitiş sözcüğüne gelince motor durur.
 */

/** Ekipte bir oturum: rolü, isteğe bağlı rol açıklaması ve modeli. */
@Serializable
data class TeamMember(
    /** Kısa rol adı (ör. "Kod yazan", "İnceleyen", "Test eden"). */
    val role: String,
    /** Role ek talimat; üyenin ilk mesajının başına eklenir. */
    val instructions: String? = null,
    /** Bu üyenin modeli. Null ise sağlayıcı geçişindeki aktif model (ya da OpenCode'un seçimi) kullanılır. */
    val model: ModelRef? = null,
)

/** Kalıcı ekip ayarı (`PUT /api/team`). */
@Serializable
data class TeamConfig(
    val members: List<TeamMember> = emptyList(),
    /** Döngü sınırı: her üyenin bir kez cevap vermesi bir turdur. Bu kadar tur bitince ekip durur. */
    val maxRounds: Int = DEFAULT_MAX_ROUNDS,
    /** Bir cevap bu sözcüğü içerirse (büyük/küçük harf fark etmez) ekip durur. */
    val stopWord: String = DEFAULT_STOP_WORD,
    /** Oturumların açılacağı proje dizini (mutlak yol). Boşsa OpenCode'un çalışma dizini. */
    val directory: String? = null,
) {
    companion object {
        const val MIN_MEMBERS = 2
        const val MAX_MEMBERS = 6
        const val MAX_ROUNDS_LIMIT = 20
        const val DEFAULT_MAX_ROUNDS = 3
        const val DEFAULT_STOP_WORD = "BİTTİ"
    }
}

@Serializable
enum class TeamRunState {
    /** Hiç başlatılmadı. */
    @SerialName("idle") IDLE,
    @SerialName("running") RUNNING,
    /** Bitiş sözcüğü ya da döngü sınırıyla kendiliğinden bitti. */
    @SerialName("finished") FINISHED,
    /** Kullanıcı durdurdu. */
    @SerialName("stopped") STOPPED,
    /** Bir oturum hata verdi ya da mesaj iletilemedi. */
    @SerialName("failed") FAILED,
}

/** Ekibin neden durduğu. */
@Serializable
enum class TeamStopReason {
    @SerialName("stop_word") STOP_WORD,
    @SerialName("round_limit") ROUND_LIMIT,
    @SerialName("user") USER,
    @SerialName("error") ERROR,
}

/** Oturumlar arasında giden bir mesaj. [fromIndex] -1 ise kullanıcının başlangıç yönergesidir. */
@Serializable
data class TeamMessage(
    val seq: Int,
    val fromIndex: Int,
    val toIndex: Int?,
    val fromRole: String,
    val toRole: String?,
    val text: String,
    val atMillis: Long,
    /** Kısaltıldıysa true (tam metin ilgili oturumun geçmişindedir). */
    val truncated: Boolean = false,
) {
    companion object {
        const val USER_INDEX = -1
        const val MAX_TEXT_CHARS = 8_000
    }
}

/** Çalışan üyenin oturumu ve durumu. */
@Serializable
data class TeamMemberState(
    val member: TeamMember,
    val sessionId: String? = null,
    /** Şu an bu üyenin cevabı bekleniyor. */
    val active: Boolean = false,
    /** Bu çalıştırmada verdiği cevap sayısı. */
    val replies: Int = 0,
)

/** `GET /api/team` yanıtı: ayar + çalışma durumu + giden mesajlar. */
@Serializable
data class TeamStatus(
    val config: TeamConfig,
    val state: TeamRunState = TeamRunState.IDLE,
    val members: List<TeamMemberState> = emptyList(),
    /** Cevabı beklenen üyenin sırası; çalışmıyorsa null. */
    val currentIndex: Int? = null,
    /** Tamamlanan tur sayısı (her üyenin bir cevabı = bir tur). */
    val round: Int = 0,
    /** Toplam cevap sayısı. */
    val turns: Int = 0,
    val stopReason: TeamStopReason? = null,
    /** Durma / hata açıklaması (Türkçe). */
    val message: String? = null,
    val startedAtMillis: Long? = null,
    val finishedAtMillis: Long? = null,
    /** Son mesajlar, eskiden yeniye. */
    val messages: List<TeamMessage> = emptyList(),
    /** Her değişiklikte artar; kumanda yalnızca değişince yeniden çizer. */
    val revision: Long = 0,
)

/** `POST /api/team/start`: ekibi verilen ilk yönergeyle başlatır. [config] doluysa önce kaydedilir. */
@Serializable
data class TeamStartRequest(
    val prompt: String,
    val config: TeamConfig? = null,
)
