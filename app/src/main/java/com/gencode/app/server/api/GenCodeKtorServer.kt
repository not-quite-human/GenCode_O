package com.gencode.app.server.api

import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Ktor (CIO) sunucusunu yaşam döngüsüyle sarar. Port kullanımdaysa [start] istisna fırlatır. */
class GenCodeKtorServer(
    private val deps: ApiDeps,
    val port: Int,
    private val host: String = "0.0.0.0",
) {
    private var engine: EmbeddedServer<*, *>? = null

    suspend fun start() { withContext(Dispatchers.IO) {
        check(engine == null) { "Sunucu zaten çalışıyor" }
        val server = embeddedServer(CIO, port = port, host = host) { gencodeModule(deps) }
        engine = server // start() sırasında iptal/hata olsa bile stop() bu örneği görsün
        try {
            server.start(wait = false)
        } catch (t: Throwable) {
            engine = null
            runCatching { server.stop(0, 0) }
            throw t
        }
    } }

    suspend fun stop() {
        withContext(Dispatchers.IO) {
            engine?.stop(gracePeriodMillis = 500, timeoutMillis = 2_000)
            engine = null
        }
    }
}
