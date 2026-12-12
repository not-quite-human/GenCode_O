package com.gencode.app.client.terminal.data

import com.gencode.app.client.chat.data.ChatApi
import com.gencode.app.client.chat.data.ChatEndpoint
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.CreateTerminalRequest
import com.gencode.app.core.api.TerminalInfo
import com.gencode.app.core.api.TerminalListResponse
import com.gencode.app.core.api.TerminalSizeRequest
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** Terminal akışının olayları (OkHttp iş parçacığından gelir). */
interface TerminalSocketListener {
    fun onOpen()
    fun onOutput(text: String)

    /** [error] null ise sunucu bağlantıyı düzgün kapattı (ör. kabuk çıktı). */
    fun onClosed(error: String?)
}

/** Terminal uçları (`/api/terminals...`) ve WebSocket bağlantısı. */
class TerminalApi(private val api: ChatApi, baseClient: OkHttpClient = OkHttpClient()) {

    private val ws = baseClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    suspend fun list(ep: ChatEndpoint): List<TerminalInfo> =
        api.get(ep, ApiPaths.TERMINALS, TerminalListResponse.serializer()).terminals

    suspend fun create(ep: ChatEndpoint, cwd: String?, rows: Int, cols: Int): TerminalInfo =
        api.post(ep, ApiPaths.TERMINALS, CreateTerminalRequest.serializer(), CreateTerminalRequest(cwd, rows, cols), TerminalInfo.serializer())

    suspend fun resize(ep: ChatEndpoint, id: String, rows: Int, cols: Int) =
        api.putNoContent(ep, ApiPaths.terminalSize(id), TerminalSizeRequest.serializer(), TerminalSizeRequest(rows, cols))

    suspend fun remove(ep: ChatEndpoint, id: String) = api.deleteNoContent(ep, ApiPaths.terminal(id))

    fun connect(ep: ChatEndpoint, id: String, listener: TerminalSocketListener): WebSocket {
        val url = ep.baseUrl.trimEnd('/').replaceFirst("http", "ws") + ApiPaths.terminalConnect(id)
        val request = Request.Builder().url(url).header("Authorization", "Bearer ${ep.token}").build()
        return ws.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = listener.onOpen()
                override fun onMessage(webSocket: WebSocket, text: String) = listener.onOutput(text)
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = listener.onOutput(bytes.utf8())
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    listener.onClosed(if (code == 1000) null else reason.ifBlank { "Bağlantı kapandı ($code)." })
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val msg = when (response?.code) {
                        401 -> "Token reddedildi."
                        404 -> "Sunucudaki GenCode terminali desteklemiyor; sunucuyu güncelle."
                        else -> t.message ?: t.javaClass.simpleName
                    }
                    listener.onClosed(msg)
                }
            },
        )
    }
}
