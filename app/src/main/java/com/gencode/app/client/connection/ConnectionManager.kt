package com.gencode.app.client.connection

import com.gencode.app.core.pairing.PairedServer
import com.gencode.app.core.pairing.PairedServerRepository
import com.gencode.app.core.pairing.PairingPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class TokenStatus { VALID, REJECTED, ERROR }

/** Ağ katmanı. Testlerde sahtesi verilir; üretimde [OkHttpServerProbe]. */
interface ServerProbe {
    /** `GET /health` → 200 ve `{"status":"ok"}` ise true. Her türlü ağ hatası false döner. */
    suspend fun health(host: String, port: Int): Boolean

    /** `GET /status` (Bearer token ile): 200 → VALID, 401 → REJECTED, diğer her şey → ERROR. */
    suspend fun tokenStatus(host: String, port: Int, token: String): TokenStatus
}

enum class ConnectionFailure {
    /** Hiçbir adres /health'e yanıt vermedi: tablet kapalı ya da Tailscale bağlı değil. */
    UNREACHABLE,
    /** Sunucu yanıt verdi ama token'ı reddetti: token yenilenmiş, yeniden eşleşmek gerekir. */
    TOKEN_REJECTED,
}

sealed interface ConnectionState {
    data object Idle : ConnectionState
    data class Connecting(val serverId: String) : ConnectionState
    data class Connected(val server: PairedServer, val host: String) : ConnectionState {
        /** Sohbet / Dosyalar / Modeller ekranlarının kullanacağı kök adres. */
        val baseUrl: String get() = "http://$host:${server.port}"
        val token: String get() = server.token
    }
    data class Failed(val serverId: String, val reason: ConnectionFailure) : ConnectionState
}

/**
 * Kumandanın sunucu bağlantısını yönetir: kayıtlı tabletler [repository]'de, bağlantı durumu [state]'te.
 *
 * Bağlanırken `hosts` listesi SIRAYLA denenir (Tailscale IP'si ilk sırada gelir); `/health`'e yanıt veren
 * ilk adres kullanılır. Sonra token `/status` ile doğrulanır: reddedilirse diğer adresleri denemenin anlamı
 * yoktur (aynı sunucu), doğrudan [ConnectionFailure.TOKEN_REJECTED] döner.
 */
class ConnectionManager(
    val repository: PairedServerRepository,
    private val probe: ServerProbe,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    /** Eşleşmeyi kaydeder ve etkin sunucu yapar (bağlanmaz). */
    suspend fun pair(payload: PairingPayload): PairedServer = repository.upsert(payload)

    suspend fun connect(server: PairedServer): ConnectionState {
        _state.value = ConnectionState.Connecting(server.id)
        val result = tryHosts(server)
        _state.value = result
        return result
    }

    fun disconnect() {
        _state.value = ConnectionState.Idle
    }

    private suspend fun tryHosts(server: PairedServer): ConnectionState {
        for (host in server.hosts) {
            if (!probe.health(host, server.port)) continue
            when (probe.tokenStatus(host, server.port, server.token)) {
                TokenStatus.VALID -> return ConnectionState.Connected(server, host)
                TokenStatus.REJECTED -> return ConnectionState.Failed(server.id, ConnectionFailure.TOKEN_REJECTED)
                TokenStatus.ERROR -> Unit // bu adres tuhaf davrandı; sıradakini dene
            }
        }
        return ConnectionState.Failed(server.id, ConnectionFailure.UNREACHABLE)
    }
}
