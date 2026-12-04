package com.gencode.app.server.proxy

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Proxy rotalarının ihtiyaç duyduğu parçalar. */
class ProxyDeps(
    val gateway: OpenCodeGateway,
    val hub: OpenCodeEventHub,
    val supervisor: OpenCodeSupervisor,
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
    fun start() = deps.hub.start(scope)

    fun close() {
        deps.hub.stop()
        scope.cancel()
        client.close()
    }

    companion object {
        fun create(endpoint: OpenCodeEndpoint, launcher: OpenCodeLauncher, log: (String) -> Unit = {}): OpenCodeProxy {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val client = OpenCodeHttp.client()
            val gateway = HttpOpenCodeGateway(client, endpoint)
            val supervisor = OpenCodeSupervisor(launcher, scope, log = log)
            val hub = OpenCodeEventHub(HttpOpenCodeEventSource(client, endpoint), gateway, supervisor, log)
            return OpenCodeProxy(ProxyDeps(gateway, hub, supervisor), scope, client)
        }
    }
}
