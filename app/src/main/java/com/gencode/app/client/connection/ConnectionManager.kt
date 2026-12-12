package com.gencode.app.client.connection

import com.gencode.app.core.pairing.DeviceKind
import com.gencode.app.core.pairing.PairedServer
import com.gencode.app.core.pairing.PairedServerRepository
import com.gencode.app.core.pairing.PairingPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class TokenStatus { VALID, REJECTED, ERROR }

/** `/health` sonucunun ağ düzeyindeki ayrıntısı: hatanın nerede olduğunu kullanıcıya söyleyebilmek için. */
enum class HealthResult {
    /** 200 ve `{"status":"ok"}`. */
    OK,

    /** Bağlantı reddedildi: adrese ulaşıldı (tablet uyanık, ağ çalışıyor) ama portu dinleyen yok → GenCode sunucusu kapalı. */
    REFUSED,

    /** Zaman aşımı / yol yok: adrese hiç ulaşılamadı (tablet uykuda, Tailscale kopmuş, ağ yok). */
    UNREACHABLE,

    /** Başka bir şey yanıt verdi (ör. yanlış uygulama). */
    ERROR,
}

/** `/status` sonucu. */
data class StatusResult(
    val token: TokenStatus,
    /** Tablette OpenCode çalışıyor mu; bilinmiyorsa null. */
    val openCodeRunning: Boolean? = null,
    /** Kumandadan "durdur" denildiyse true (bu durumda OpenCode'un kapalı olması beklenir). */
    val paused: Boolean = false,
)

/** Ağ katmanı. Testlerde sahtesi verilir; üretimde [OkHttpServerProbe]. */
interface ServerProbe {
    /** `GET /health`. Hiçbir zaman istisna fırlatmaz. */
    suspend fun health(host: String, port: Int): HealthResult

    /** `GET /status` (Bearer token ile): 200 → VALID, 401 → REJECTED, diğer her şey → ERROR. */
    suspend fun status(host: String, port: Int, token: String): StatusResult
}

/** Telefonun kendi ağ durumu (hata teşhisi için). Testlerde sahtesi verilir; üretimde [AndroidPhoneNetwork]. */
interface PhoneNetwork {
    /** Telefonun herhangi bir ağ bağlantısı var mı. */
    fun isOnline(): Boolean

    /** Telefonda Tailscale (100.64.0.0/10 adresli bir arayüz) açık mı. */
    fun hasTailscale(): Boolean

    companion object {
        /** Teşhis yapmayan varsayılan: her şey yolunda kabul edilir. */
        val Unknown = object : PhoneNetwork {
            override fun isOnline() = true
            override fun hasTailscale() = true
        }
    }
}

/** Etkin olmayan bir sunucunun hafif yoklaması ([ConnectionManager.ping]) sonucu. */
enum class Reachability {
    /** En az bir adreste GenCode yanıt veriyor. */
    ONLINE,

    /** Cihaza ulaşılıyor ama GenCode portu kapalı. */
    APP_OFF,

    /** Hiçbir adrese ulaşılamıyor. */
    OFFLINE,
}

enum class ConnectionFailure {
    /** Telefonun internet / Wi-Fi bağlantısı yok. */
    NO_NETWORK,

    /** Tabletin Tailscale adresi var ama telefonda Tailscale kapalı. */
    PHONE_TAILSCALE_OFF,

    /** Telefon tarafı hazır ama tablete hiç ulaşılamıyor: tablet uykuda/kapalı ya da tablette Tailscale kopmuş. */
    TABLET_UNREACHABLE,

    /** Tablete ulaşıldı ama GenCode sunucusu (port) yanıt vermiyor: tabletteki uygulama/servis kapanmış. */
    SERVER_DOWN,

    /** Sunucu yanıt verdi ama token'ı reddetti: token yenilenmiş, yeniden eşleşmek gerekir. */
    TOKEN_REJECTED,
}

sealed interface ConnectionState {
    data object Idle : ConnectionState

    /** [previous] dolu ise bu, o hatadan sonraki otomatik yeniden denemedir. */
    data class Connecting(val serverId: String, val previous: ConnectionFailure? = null) : ConnectionState

    data class Connected(val server: PairedServer, val host: String) : ConnectionState {
        /** Sohbet / Dosyalar / Modeller ekranlarının kullanacağı kök adres. */
        val baseUrl: String get() = "http://$host:${server.port}"
        val token: String get() = server.token
    }

    data class Failed(val serverId: String, val reason: ConnectionFailure) : ConnectionState
}

/** Bağlıyken tabletteki OpenCode'un durumu (bağlantı durumundan ayrı tutulur ki SSE yeniden kurulmasın). */
data class RemoteStatus(val openCodeRunning: Boolean, val paused: Boolean)

/**
 * Kumandanın sunucu bağlantısını yönetir: kayıtlı tabletler [repository]'de, bağlantı durumu [state]'te.
 *
 * Bağlanırken `hosts` listesi SIRAYLA denenir (Tailscale IP'si ilk sırada gelir); `/health`'e yanıt veren
 * ilk adres kullanılır. Sonra token `/status` ile doğrulanır: reddedilirse diğer adresleri denemenin anlamı
 * yoktur (aynı sunucu), doğrudan [ConnectionFailure.TOKEN_REJECTED] döner. Hiçbir adres yanıt vermezse
 * hatanın nedeni ([ConnectionFailure]) ağ ayrıntılarından ve telefonun ağ durumundan çıkarılır.
 */
class ConnectionManager(
    val repository: PairedServerRepository,
    private val probe: ServerProbe,
    private val phone: PhoneNetwork = PhoneNetwork.Unknown,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _remote = MutableStateFlow<RemoteStatus?>(null)

    /** Bağlıyken son okunan OpenCode durumu; bilinmiyorsa null. */
    val remote: StateFlow<RemoteStatus?> = _remote.asStateFlow()

    private val connectLock = Mutex()

    /** Eşleşmeyi kaydeder ve etkin sunucu yapar (bağlanmaz). */
    suspend fun pair(payload: PairingPayload, kind: DeviceKind? = null): PairedServer = repository.upsert(payload, kind)

    /**
     * Bağlanmadan, yalnızca `/health` ile sunucunun ayakta olup olmadığına bakar (liste ve hızlı geçiş
     * ekranındaki durum noktası için). Adresler sırayla denenir; ilk OK yeterlidir. Token denetlenmez.
     */
    suspend fun ping(server: PairedServer): Reachability {
        var refused = false
        for (host in server.hosts) {
            when (probe.health(host, server.port)) {
                HealthResult.OK -> return Reachability.ONLINE
                HealthResult.REFUSED -> refused = true
                HealthResult.UNREACHABLE, HealthResult.ERROR -> Unit
            }
        }
        return if (refused) Reachability.APP_OFF else Reachability.OFFLINE
    }

    /** Aynı anda tek bağlantı denemesi yapılır (otomatik yeniden deneme ile elle "Yeniden dene" çakışmasın). */
    suspend fun connect(server: PairedServer): ConnectionState = connectLock.withLock {
        val previous = (_state.value as? ConnectionState.Failed)?.takeIf { it.serverId == server.id }?.reason
        val current = _state.value
        // Zaten bu sunucuya bağlıysak "Bağlanıyor…" gösterip ekranı söküp takmayalım; yalnızca adresi doğrula.
        if (current !is ConnectionState.Connected || current.server.id != server.id) {
            _state.value = ConnectionState.Connecting(server.id, previous)
        }
        val result = tryHosts(server)
        _state.value = result
        if (result !is ConnectionState.Connected) _remote.value = null
        result
    }

    fun disconnect() {
        _state.value = ConnectionState.Idle
        _remote.value = null
    }

    /**
     * Bağlıyken kullanılan adresin hâlâ yanıt verip vermediğine bakar (kalp atışı) ve OpenCode durumunu günceller.
     * Bağlı değilse false döner.
     */
    suspend fun checkAlive(): Boolean {
        val c = _state.value as? ConnectionState.Connected ?: return false
        val s = probe.status(c.host, c.server.port, c.server.token)
        return when (s.token) {
            TokenStatus.VALID -> {
                s.openCodeRunning?.let { _remote.value = RemoteStatus(it, s.paused) }
                true
            }
            TokenStatus.REJECTED -> {
                if (_state.value == c) _state.value = ConnectionState.Failed(c.server.id, ConnectionFailure.TOKEN_REJECTED)
                _remote.value = null
                false
            }
            TokenStatus.ERROR -> false
        }
    }

    /** Uzaktan bir işlemden (ör. yeniden başlatma) sonra OpenCode durumunu elle günceller. */
    fun updateRemote(status: RemoteStatus) {
        if (_state.value is ConnectionState.Connected) _remote.value = status
    }

    private suspend fun tryHosts(server: PairedServer): ConnectionState {
        var refused = false
        for (host in server.hosts) {
            when (probe.health(host, server.port)) {
                HealthResult.OK -> Unit
                HealthResult.REFUSED -> { refused = true; continue }
                HealthResult.UNREACHABLE, HealthResult.ERROR -> continue
            }
            val s = probe.status(host, server.port, server.token)
            when (s.token) {
                TokenStatus.VALID -> {
                    s.openCodeRunning?.let { _remote.value = RemoteStatus(it, s.paused) }
                    return ConnectionState.Connected(server, host)
                }
                TokenStatus.REJECTED -> return ConnectionState.Failed(server.id, ConnectionFailure.TOKEN_REJECTED)
                TokenStatus.ERROR -> Unit // bu adres tuhaf davrandı; sıradakini dene
            }
        }
        return ConnectionState.Failed(server.id, diagnose(server, refused))
    }

    private fun diagnose(server: PairedServer, refused: Boolean): ConnectionFailure = when {
        refused -> ConnectionFailure.SERVER_DOWN
        !phone.isOnline() -> ConnectionFailure.NO_NETWORK
        server.hosts.any(::isTailscaleHost) && !phone.hasTailscale() -> ConnectionFailure.PHONE_TAILSCALE_OFF
        else -> ConnectionFailure.TABLET_UNREACHABLE
    }

    companion object {
        /** Tailscale adresi mi: 100.64.0.0/10 (CGNAT), fd7a:115c:a1e0::/48 ya da MagicDNS (*.ts.net). */
        fun isTailscaleHost(host: String): Boolean {
            val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
            if (h.endsWith(".ts.net")) return true
            if (h.startsWith("fd7a:115c:a1e0:")) return true
            return isTailscaleIpv4(h)
        }

        fun isTailscaleIpv4(ip: String): Boolean {
            val parts = ip.split('.')
            if (parts.size != 4) return false
            val nums = parts.map { it.toIntOrNull() ?: return false }
            if (nums.any { it !in 0..255 }) return false
            return nums[0] == 100 && nums[1] in 64..127
        }
    }
}
