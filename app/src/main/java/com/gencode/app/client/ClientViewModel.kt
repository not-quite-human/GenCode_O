package com.gencode.app.client

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gencode.app.GenCodeApplication
import com.gencode.app.client.connection.ConnectionManager
import com.gencode.app.client.chat.data.ApiException
import com.gencode.app.client.chat.data.ChatApi
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.client.connection.ConnectionState
import com.gencode.app.client.power.PowerApi
import com.gencode.app.core.api.PowerResponse
import okhttp3.OkHttpClient
import com.gencode.app.core.pairing.InvalidReason
import com.gencode.app.core.pairing.PairedServer
import com.gencode.app.core.pairing.PairingParseResult
import com.gencode.app.core.pairing.PairingPayload
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withTimeoutOrNull
import com.gencode.app.client.connection.ConnectionFailure
import com.gencode.app.client.connection.RemoteStatus
import com.gencode.app.client.connection.Reachability
import com.gencode.app.core.pairing.DeviceKind
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay

/** Eşleştirme sırasında kullanıcıya gösterilecek hata. */
sealed interface PairError {
    data object NotGenCode : PairError
    data class UnsupportedVersion(val version: Int) : PairError
    data class Invalid(val reason: InvalidReason) : PairError
}

data class ClientUi(
    val loaded: Boolean = false,
    val servers: List<PairedServer> = emptyList(),
    val activeId: String? = null,
    val connection: ConnectionState = ConnectionState.Idle,
    val pairError: PairError? = null,
    /** Tabletin uzaktan aç/kapa durumu; bilinmiyorsa null. */
    val power: PowerResponse? = null,
    val powerBusy: Boolean = false,
    val powerError: String? = null,
    /** Bağlıyken tabletteki OpenCode durumu; bilinmiyorsa null. */
    val remote: RemoteStatus? = null,
    /** Bağlantı koptuysa bir sonraki otomatik denemenin zamanı (epoch ms); yoksa null. */
    val nextRetryAt: Long? = null,
    /** Etkin olmayan sunucuların son yoklama sonucu (id → durum); henüz yoklanmadıysa yoktur. */
    val reachability: Map<String, Reachability> = emptyMap(),
)

class ClientViewModel(
    private val manager: ConnectionManager,
    private val powerApi: PowerApi = PowerApi(ChatApi(OkHttpClient())),
) : ViewModel() {

    private val repo = manager.repository
    private val loaded = MutableStateFlow(false)
    private val pairError = MutableStateFlow<PairError?>(null)
    private var connectJob: Job? = null

    private data class PowerUi(val power: PowerResponse? = null, val busy: Boolean = false, val error: String? = null)
    private val powerUi = MutableStateFlow(PowerUi())

    private val nextRetryAt = MutableStateFlow<Long?>(null)
    private val reachability = MutableStateFlow<Map<String, Reachability>>(emptyMap())

    /** Otomatik yeniden bağlanma döngüsünü beklemeden uyandırır ("Yeniden dene", ağ değişti). */
    private val kicks = Channel<Unit>(Channel.CONFLATED)

    val ui: StateFlow<ClientUi> = combine(
        combine(repo.state, manager.state, loaded, pairError) { s, c, l, e -> ClientUi(l, s.servers, s.activeId, c, e) },
        powerUi,
        manager.remote,
        combine(nextRetryAt, reachability) { n, m -> n to m },
    ) { base, p, r, (next, reach) ->
        base.copy(power = p.power, powerBusy = p.busy, powerError = p.error, remote = r, nextRetryAt = next, reachability = reach)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ClientUi())

    private fun endpoint(): ChatEndpoint? =
        (manager.state.value as? ConnectionState.Connected)?.let { ChatEndpoint(it.baseUrl, it.token) }

    /** Bağlı tabletin güç durumunu okur (sessizce; hata göstermez). */
    fun refreshPower() {
        val ep = endpoint() ?: return
        viewModelScope.launch {
            runCatching { powerApi.state(ep) }.onSuccess { r -> powerUi.update { it.copy(power = r) } }
        }
    }

    /** Tablette OpenCode'u ve servisleri durdurur (Ktor açık kalır, geri başlatılabilir). Tailscale'e dokunmaz. */
    fun stopRemote() = powerAction { powerApi.stop(it) }

    fun startRemote() = powerAction { powerApi.start(it) }

    /** Tabletteki OpenCode'u tek dokunuşla yeniden başlatır (çökmüş ya da durdurulmuş olsa da). */
    fun restartRemote() = powerAction { powerApi.restart(it) }

    private fun powerAction(call: suspend (ChatEndpoint) -> PowerResponse) {
        val ep = endpoint() ?: return
        if (powerUi.value.busy) return
        powerUi.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val r = call(ep)
                powerUi.update { PowerUi(power = r) }
                manager.updateRemote(RemoteStatus(r.openCodeRunning, r.state == PowerResponse.STOPPED))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: ApiException) {
                powerUi.update { it.copy(busy = false, error = e.message) }
            } catch (e: Exception) {
                powerUi.update { it.copy(busy = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    init {
        viewModelScope.launch {
            repo.load()
            loaded.value = true
            // Açılışta etkin sunucuya bağlanmayı [keepConnected] döngüsü üstlenir; burada yalnızca onu uyandırırız.
            kicks.trySend(Unit)
        }
    }

    /**
     * Uygulama ön plandayken çalışan bağlantı bekçisi (ekran STARTED olduğunda başlatılır, arka plana geçince iptal olur):
     *
     * - Bağlıyken [HEARTBEAT_MS]'de bir `/status` ile kalp atışı; art arda [MISSES_BEFORE_RECONNECT] kez yanıt
     *   gelmezse diğer adresler de denenir (ör. Tailscale koptuysa yerel ağ), hiçbiri yanıt vermezse bağlantı
     *   koptu sayılır ve nedeni gösterilir.
     * - Bağlantı kopmuşsa artan aralıklarla ([RETRY_DELAYS_MS]) kendiliğinden yeniden dener. Ağ değişince
     *   ya da "Yeniden dene"ye basılınca beklemeden dener.
     * - Token reddedildiyse denemez: QR'ı yeniden okutmak gerekir.
     */
    suspend fun keepConnected(networkChanges: Flow<Unit> = emptyFlow()) = coroutineScope {
        launch { networkChanges.collect { kicks.trySend(Unit) } }
        var misses = 0
        var attempt = 0
        // Arka plandan dönüldüğünde (saatler geçmiş olabilir) bağlantıyı hemen yokla.
        var wait = 0L
        while (true) {
            if (wait > 0) withTimeoutOrNull(wait) { kicks.receive() }
            wait = 0
            if (!loaded.value) { wait = 200; continue }
            val server = repo.state.value.active
            if (server == null) { nextRetryAt.value = null; wait = Long.MAX_VALUE; continue }
            when (val c = manager.state.value) {
                is ConnectionState.Connected -> {
                    attempt = 0
                    nextRetryAt.value = null
                    if (c.server.id != server.id) { connectNow(server); continue }
                    if (manager.checkAlive()) {
                        misses = 0
                        wait = HEARTBEAT_MS
                    } else if (manager.state.value is ConnectionState.Connected && ++misses >= MISSES_BEFORE_RECONNECT) {
                        misses = 0
                        connectNow(server)
                    } else {
                        wait = MISS_RETRY_MS
                    }
                }
                is ConnectionState.Failed -> {
                    if (c.reason == ConnectionFailure.TOKEN_REJECTED && c.serverId == server.id) {
                        nextRetryAt.value = null
                        wait = Long.MAX_VALUE
                        continue
                    }
                    val delayMs = RETRY_DELAYS_MS[attempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
                    nextRetryAt.value = System.currentTimeMillis() + delayMs
                    val kicked = withTimeoutOrNull(delayMs) { kicks.receive() } != null
                    nextRetryAt.value = null
                    if (!kicked) attempt++ else attempt = 0
                    connectNow(server)
                }
                is ConnectionState.Connecting -> wait = 300
                ConnectionState.Idle -> connectNow(server)
            }
        }
    }

    private suspend fun connectNow(server: PairedServer) {
        connectJob?.cancel()
        manager.connect(server)
    }

    /** Kameradan okunan ham metin. Başarılıysa [onSuccess] çağrılır. */
    fun onQrScanned(raw: String?, onSuccess: () -> Unit) {
        when (val r = PairingPayload.parse(raw)) {
            is PairingParseResult.Ok -> pair(r.payload, onSuccess)
            PairingParseResult.NotGenCode -> pairError.value = PairError.NotGenCode
            is PairingParseResult.UnsupportedVersion -> pairError.value = PairError.UnsupportedVersion(r.version)
            is PairingParseResult.Invalid -> pairError.value = PairError.Invalid(r.reason)
        }
    }

    /**
     * Sunucu listesi ya da hızlı geçiş ekranı açıkken çalışır: etkin olmayan sunucuları [OTHERS_PING_MS]'de bir
     * hafifçe yoklar (yalnızca `/health`), her birinin ayrı durumunu [ClientUi.reachability]'ye yazar.
     */
    suspend fun monitorOthers() = coroutineScope {
        while (true) {
            val state = repo.state.value
            val others = state.servers.filter { it.id != state.activeId }
            val results = others.map { s -> async { s.id to manager.ping(s) } }.awaitAll()
            reachability.value = results.toMap()
            delay(OTHERS_PING_MS)
        }
    }

    /** Kayıtlı sunucunun adını / türünü değiştirir. */
    fun edit(server: PairedServer, name: String, kind: DeviceKind) {
        viewModelScope.launch { repo.edit(server.id, name, kind) }
    }

    /** Elle giriş: [hosts] virgül/boşlukla ayrılmış adresler. */
    fun onManualEntry(
        name: String,
        hosts: String,
        port: String,
        token: String,
        kind: DeviceKind = DeviceKind.ANDROID,
        onSuccess: () -> Unit,
    ) {
        val portNumber = port.trim().toIntOrNull() ?: -1
        val list = hosts.split(',', ' ', ';', '\n').map(String::trim).filter(String::isNotEmpty)
        when (val r = PairingPayload.validate(name, list, portNumber, token)) {
            is PairingParseResult.Ok -> pair(r.payload, onSuccess, kind)
            is PairingParseResult.Invalid -> pairError.value = PairError.Invalid(r.reason)
            else -> pairError.value = PairError.Invalid(InvalidReason.FORMAT)
        }
    }

    fun clearPairError() { pairError.update { null } }

    private fun pair(payload: PairingPayload, onSuccess: () -> Unit, kind: DeviceKind? = null) {
        pairError.value = null
        viewModelScope.launch {
            val server = manager.pair(payload, kind)
            onSuccess()
            connect(server)
        }
    }

    fun select(server: PairedServer) {
        // Etkin olan artık yoklanmaz; eski etkin olan bir sonraki turda yoklanır.
        reachability.update { it - server.id }
        viewModelScope.launch { repo.setActive(server.id) }
        connect(server)
    }

    /** Bağlantı bekçisini beklemeden şimdi denemeye zorlar. */
    fun retry() { kicks.trySend(Unit) }

    fun forget(server: PairedServer) {
        viewModelScope.launch {
            val wasActive = repo.state.value.activeId == server.id
            repo.remove(server.id)
            if (wasActive) {
                connectJob?.cancel()
                manager.disconnect()
                repo.state.value.active?.let(::connect)
            }
        }
    }

    private fun connect(server: PairedServer) {
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            manager.connect(server)
            kicks.trySend(Unit) // bekçi yeni duruma göre (kalp atışı / yeniden deneme) devam etsin
        }
    }

    companion object {
        const val HEARTBEAT_MS = 15_000L
        const val MISS_RETRY_MS = 3_000L
        const val MISSES_BEFORE_RECONNECT = 2

        /** Etkin olmayan sunucuların yoklanma aralığı. */
        const val OTHERS_PING_MS = 20_000L

        /** Kopunca: 2 sn, 5 sn, 10 sn, 20 sn, sonra 30 sn'de bir. */
        val RETRY_DELAYS_MS = longArrayOf(2_000, 5_000, 10_000, 20_000, 30_000)

        val Factory = viewModelFactory {
            initializer { ClientViewModel((this[APPLICATION_KEY] as GenCodeApplication).connectionManager) }
        }
    }
}
