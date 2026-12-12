package com.gencode.app.server.proxy

import com.gencode.app.server.models.ProviderManager
import com.gencode.app.server.models.ProviderStore
import com.gencode.app.server.team.TeamRelay
import com.gencode.app.server.team.TeamStore
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Proxy rotalarının ihtiyaç duyduğu parçalar. */
class ProxyDeps(
    val gateway: OpenCodeGateway,
    val hub: OpenCodeEventHub,
    val supervisor: OpenCodeSupervisor,
    /** Sağlayıcı geçişi (`/api/models...`). Null ise geçiş kapalıdır ve model uçları yoktur. */
    val models: ProviderManager? = null,
    /** Ekip aktarımı (`/api/team...`). Null ise ekip uçları yoktur. */
    val team: TeamRelay? = null,
)

/**
 * Proxy katmanının yaşam döngüsü: tek HTTP istemcisi, süpervizör, olay dağıtıcısı.
 * Servis, Ktor ile birlikte [start]/[close] çağırır.
 */
class OpenCodeProxy private constructor(
    val deps: ProxyDeps,
    private val scope: CoroutineScope,
    private val client: HttpClient,
) {
    /** Olay akışı dinlemeyi başlatır. OpenCode henüz açılmadıysa hub yeniden dener. */
    fun start() {
        deps.launchFailover(scope)
        deps.launchTeamRelay(scope)
        deps.hub.start(scope)
    }

    /** Uzaktan durdurma: olay akışı ve otomatik yeniden başlatma durur (OpenCode'u kapatmak çağıranın işi). */
    fun pause() {
        deps.supervisor.paused = true
        deps.hub.stop()
    }

    /** Uzaktan başlatma: otomatik yeniden başlatma açılır, olay akışı yeniden dinlenir. */
    fun resume() {
        deps.supervisor.paused = false
        deps.hub.start(scope)
    }

    fun close() {
        deps.hub.stop()
        scope.cancel()
        client.close()
    }

    companion object {
        fun create(
            endpoint: OpenCodeEndpoint,
            launcher: OpenCodeLauncher,
            providerStore: ProviderStore? = null,
            teamStore: TeamStore? = null,
            log: (String) -> Unit = {},
        ): OpenCodeProxy {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val client = OpenCodeHttp.client()
            val gateway = HttpOpenCodeGateway(client, endpoint)
            val supervisor = OpenCodeSupervisor(launcher, scope, log = log)
            val hub = OpenCodeEventHub(HttpOpenCodeEventSource(client, endpoint), gateway, supervisor, log)
            val models = providerStore?.let { ProviderManager(it, gateway, publish = hub::publish, log = log) }
            val team = teamStore?.let { store ->
                TeamRelay(
                    store = store,
                    gateway = gateway,
                    publish = hub::publish,
                    beforePrompt = { sid, req -> models?.beforePrompt(sid, req) ?: req },
                    failoverEnabled = { models?.hasList() ?: false },
                    log = log,
                )
            }
            return OpenCodeProxy(ProxyDeps(gateway, hub, supervisor, models, team), scope, client)
        }
    }
}

/**
 * Sağlayıcı geçişini olay akışına bağlar: hub'daki her olay sırayla [ProviderManager.onEvent]'e verilir.
 * Hub'dan ÖNCE çağrılmalı (UNDISPATCHED: abonelik bu çağrı dönmeden kurulur, ilk olaylar kaçmaz).
 * Yönetici durumunu ilk olayda DataStore'dan yükler.
 */
internal fun ProxyDeps.launchFailover(scope: CoroutineScope) {
    val manager = models ?: return
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        hub.events.collect { manager.onEvent(it.event) }
    }
}


/**
 * Ekip aktarımını olay akışına bağlar: hub'daki her olay sırayla [TeamRelay.onEvent]'e verilir.
 * [launchFailover] ile aynı kurallar: hub'dan ÖNCE çağrılmalı (UNDISPATCHED).
 */
internal fun ProxyDeps.launchTeamRelay(scope: CoroutineScope) {
    val relay = team ?: return
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        hub.events.collect { relay.onEvent(it.event) }
    }
}
