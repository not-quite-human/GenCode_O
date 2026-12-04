package com.gencode.app.server.proxy

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * OpenCode'un `GET /api/event` SSE akışını tek bir uzun ömürlü HTTP bağlantısıyla okur.
 * Çerçeve biçimi (opencode `packages/server/src/event-feed.ts`): `data: {json}` + boş satır; her 15 sn'de
 * `: heartbeat` yorumu. İlk olay `server.connected`'tır.
 *
 * Ölü bağlantıyı yakalamak için her satır okuması [idleTimeoutMs] ile sınırlıdır (heartbeat 15 sn olduğundan
 * 45 sn sessizlik bağlantının koptuğu anlamına gelir); bu durumda [OpenCodeUnavailableException] fırlar.
 */
class HttpOpenCodeEventSource(
    private val client: HttpClient,
    private val endpoint: OpenCodeEndpoint,
    private val idleTimeoutMs: Long = 45_000,
) : OpenCodeEventSource {

    override fun open(): Flow<String> = channelFlow {
        try {
            client.prepareGet(endpoint.url("/api/event")) {
                header(HttpHeaders.Accept, "text/event-stream")
                header(HttpHeaders.CacheControl, "no-cache")
                endpoint.authorization()?.let { header(HttpHeaders.Authorization, it) }
                timeout {
                    requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                    socketTimeoutMillis = idleTimeoutMs
                }
            }.execute { response ->
                if (response.status.value == 401) throw OpenCodeAuthException()
                if (!response.status.isSuccess()) {
                    throw OpenCodeHttpException(response.status.value, null, response.bodyAsText().take(300).ifBlank { "HTTP ${response.status.value}" })
                }
                val channel = response.bodyAsChannel()
                val parser = SseDataParser()
                while (true) {
                    val read = withTimeoutOrNull(idleTimeoutMs) { Line(channel.readUTF8Line()) }
                        ?: throw OpenCodeUnavailableException(IOException("OpenCode olay akışı $idleTimeoutMs ms sessiz kaldı"))
                    val line = read.value ?: break // bağlantı kapandı
                    parser.feed(line)?.let { send(it) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OpenCodeException) {
            throw e
        } catch (e: IOException) {
            throw OpenCodeUnavailableException(e)
        }
    }

    /** `readUTF8Line()` akış sonunda null döndürür; zaman aşımından ayırt etmek için sarılır. */
    private class Line(val value: String?)
}
