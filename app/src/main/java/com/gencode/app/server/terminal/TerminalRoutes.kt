package com.gencode.app.server.terminal

import com.gencode.app.core.api.ApiError
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.CreateTerminalRequest
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.TerminalListResponse
import com.gencode.app.core.api.TerminalSizeRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException

class TerminalDeps(val backend: TerminalBackend)

/**
 * Terminal uçları (token korumalı; WebSocket de aynı Bearer token ile açılır):
 *   GET    /api/terminals                 açık terminaller
 *   POST   /api/terminals                 yeni terminal {cwd?, rows, cols}
 *   PUT    /api/terminals/{id}/size       boyut {rows, cols}
 *   DELETE /api/terminals/{id}            terminali kapat
 *   WS     /api/terminals/{id}/connect    metin çerçeveleri: kumanda → klavye girdisi, sunucu → terminal çıktısı
 *
 * Kabuk sunucuda, OpenCode'un çalıştığı Linux ortamında açılır; kumanda yalnızca ekranı ve klavyeyi taşır.
 */
internal fun Route.terminalRoutes(deps: TerminalDeps) {
    val backend = deps.backend

    get(ApiPaths.TERMINALS) { call.guardedTerminal { call.respond(TerminalListResponse(backend.list())) } }
    post(ApiPaths.TERMINALS) {
        call.guardedTerminal {
            val req = call.body(CreateTerminalRequest.serializer())
            req.cwd?.let { if (!it.startsWith("/") || '\u0000' in it) throw TerminalException("bad_request", "Klasör mutlak bir yol olmalı.", 400) }
            call.respond(backend.create(req))
        }
    }
    put(ApiPaths.terminalSize("{id}")) {
        call.guardedTerminal {
            val req = call.body(TerminalSizeRequest.serializer())
            backend.resize(call.parameters["id"].orEmpty(), req.rows, req.cols)
            call.respond(HttpStatusCode.NoContent)
        }
    }
    delete(ApiPaths.terminal("{id}")) {
        call.guardedTerminal {
            backend.remove(call.parameters["id"].orEmpty())
            call.respond(HttpStatusCode.NoContent)
        }
    }
    webSocket(ApiPaths.terminalConnect("{id}")) {
        val id = call.parameters["id"].orEmpty()
        val output = Channel<String>(Channel.UNLIMITED)
        val stream = try {
            backend.connect(
                id,
                object : TerminalListener {
                    override fun onOutput(text: String) { output.trySend(text) }
                    override fun onClosed(reason: String) { output.close() }
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: TerminalException) {
            close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, e.message.take(120)))
            return@webSocket
        }
        // Çıktı: terminal kapanınca (kanal kapanır) WebSocket de kapanır.
        val pump = launch {
            for (text in output) send(Frame.Text(text))
            close(CloseReason(CloseReason.Codes.NORMAL, "terminal kapandı"))
        }
        try {
            for (frame in incoming) {
                if (frame is Frame.Text) stream.send(frame.readText())
            }
        } finally {
            stream.close()
            pump.cancel()
        }
    }
}

private suspend fun <T> ApplicationCall.body(serializer: KSerializer<T>): T {
    val text = receiveText()
    return try {
        GenCodeJson.instance.decodeFromString(serializer, text)
    } catch (e: SerializationException) {
        throw TerminalException("bad_request", "Geçersiz JSON gövdesi.", 400)
    } catch (e: IllegalArgumentException) {
        throw TerminalException("bad_request", "Geçersiz JSON gövdesi.", 400)
    }
}

private suspend fun ApplicationCall.guardedTerminal(block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: TerminalException) {
        respond(HttpStatusCode.fromValue(e.httpStatus), ApiError(e.code, e.message))
    }
}
