package com.gencode.app.server.terminal

import com.gencode.app.core.api.CreateTerminalRequest
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.TerminalInfo
import com.gencode.app.server.proxy.OpenCodeEndpoint
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * OpenCode PTY API'si üzerinden terminal (kaynak: opencode `packages/protocol/openapi.json` → `/api/pty...`,
 * WebSocket biçimi `packages/core/src/pty/protocol.ts`):
 *
 * | GenCode            | OpenCode                                                      |
 * |--------------------|---------------------------------------------------------------|
 * | list               | `GET    /api/pty` → `{data:[Pty]}`                            |
 * | create             | `POST   /api/pty` `{cwd?, title, env}` → `{data:Pty}`         |
 * | resize             | `PUT    /api/pty/{id}` `{size:{rows,cols}}`                   |
 * | remove             | `DELETE /api/pty/{id}`                                        |
 * | connect            | `POST /api/pty/{id}/connect-token` (başlık x-opencode-ticket: 1) → bilet, sonra |
 * |                    | WebSocket `/api/pty/{id}/connect?ticket=` (imleç verilmez: tüm çıktı yeniden oynatılır) |
 *
 * WebSocket: sunucudan gelen metin çerçeveleri ham terminal çıktısıdır; 0x00 ile başlayan ikili çerçeve
 * imleç bilgisidir (atlanır). Girdi metin çerçevesiyle gönderilir.
 */
class OpenCodeTerminalBackend(
    private val endpoint: OpenCodeEndpoint,
    baseClient: OkHttpClient = OkHttpClient(),
) : TerminalBackend {

    private val http = baseClient.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // WebSocket okuması süresizdir (terminal saatlerce boş durabilir); kopukluğu ping yakalar.
    private val ws = http.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()

    private val json = GenCodeJson.instance
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    override suspend fun list(): List<TerminalInfo> {
        val body = call(request("/api/pty").get().build())
        val data = body.jsonObject["data"] as? JsonArray ?: return emptyList()
        return data.mapNotNull { (it as? JsonObject)?.let(::toInfo) }
    }

    override suspend fun create(request: CreateTerminalRequest): TerminalInfo {
        val payload = buildJsonObject {
            request.cwd?.takeIf { it.isNotBlank() }?.let { put("cwd", it) }
            put("title", "GenCode")
            putJsonObject("env") {
                put("TERM", "xterm-256color")
                put("COLORTERM", "truecolor")
            }
        }
        val body = call(request("/api/pty").post(payload.toString().toRequestBody(jsonType)).build())
        val info = (body.jsonObject["data"] as? JsonObject)?.let(::toInfo)
            ?: throw TerminalException("opencode_error", "OpenCode terminal oluşturmadı (beklenmeyen yanıt).")
        runCatching { resize(info.id, request.rows, request.cols) }
        return info
    }

    override suspend fun resize(id: String, rows: Int, cols: Int) {
        val payload = buildJsonObject {
            putJsonObject("size") {
                put("rows", rows.coerceIn(1, 1000))
                put("cols", cols.coerceIn(1, 1000))
            }
        }
        call(request("/api/pty/${checkId(id)}").put(payload.toString().toRequestBody(jsonType)).build())
    }

    override suspend fun remove(id: String) {
        call(request("/api/pty/${checkId(id)}").delete().build(), allowEmpty = true)
    }

    override suspend fun connect(id: String, listener: TerminalListener): TerminalStream {
        val ptyId = checkId(id)
        val tokenBody = call(
            request("/api/pty/$ptyId/connect-token")
                .header("x-opencode-ticket", "1")
                .post("{}".toRequestBody(jsonType))
                .build(),
        )
        val ticket = ((tokenBody.jsonObject["data"] as? JsonObject)?.get("ticket") as? JsonPrimitive)?.content
            ?: throw TerminalException("opencode_error", "OpenCode terminal bileti vermedi.")
        val wsUrl = endpoint.url("/api/pty/$ptyId/connect").replaceFirst("http", "ws") +
            "?ticket=" + java.net.URLEncoder.encode(ticket, "UTF-8")
        val socket = ws.newWebSocket(
            Request.Builder().url(wsUrl).apply { endpoint.authorization()?.let { header("Authorization", it) } }.build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) = listener.onOutput(text)

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (bytes.size > 0 && bytes[0] == 0.toByte()) return // imleç bilgisi
                    listener.onOutput(bytes.utf8())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    listener.onClosed(reason.ifBlank { "kapandı ($code)" })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    listener.onClosed(t.message ?: t.javaClass.simpleName)
                }
            },
        )
        return object : TerminalStream {
            override fun send(text: String) = socket.send(text)
            override fun close() { socket.close(1000, null) }
        }
    }

    private fun request(path: String): Request.Builder = Request.Builder()
        .url(endpoint.url(path))
        .header("Accept", "application/json")
        .apply { endpoint.authorization()?.let { header("Authorization", it) } }

    private suspend fun call(req: Request, allowEmpty: Boolean = false): JsonElement = withContext(Dispatchers.IO) {
        val response = try {
            http.newCall(req).await()
        } catch (e: IOException) {
            throw TerminalException("opencode_unavailable", "OpenCode'a ulaşılamadı; sunucuda çalışıyor mu?", 503)
        }
        response.use { r ->
            val text = r.body.string()
            when {
                r.code == 404 && text.contains("Pty") -> throw TerminalException("not_found", "Terminal bulunamadı (kapanmış olabilir).", 404)
                r.code == 404 -> throw TerminalException(
                    "unsupported",
                    "Bu OpenCode sürümü terminal (PTY) API'sini desteklemiyor. Sunucuda OpenCode'u güncelle.",
                    501,
                )
                r.code == 401 -> throw TerminalException("opencode_auth_failed", "OpenCode parolası reddedildi.", 502)
                !r.isSuccessful -> throw TerminalException("opencode_error", "OpenCode terminal hatası (HTTP ${r.code}).", 502)
            }
            if (text.isBlank()) {
                if (allowEmpty) JsonObject(emptyMap()) else throw TerminalException("opencode_error", "OpenCode boş yanıt döndürdü.")
            } else {
                runCatching { json.parseToJsonElement(text) }.getOrElse { JsonObject(emptyMap()) }
            }
        }
    }

    companion object {
        private val ID = Regex("^pty[A-Za-z0-9_-]*$")

        internal fun checkId(id: String): String {
            if (!ID.matches(id) || id.length > 100) throw TerminalException("bad_request", "Geçersiz terminal kimliği.", 400)
            return id
        }

        internal fun toInfo(o: JsonObject): TerminalInfo? {
            val id = (o["id"] as? JsonPrimitive)?.content ?: return null
            return TerminalInfo(
                id = id,
                title = (o["title"] as? JsonPrimitive)?.content.orEmpty(),
                cwd = (o["cwd"] as? JsonPrimitive)?.content.orEmpty(),
                status = (o["status"] as? JsonPrimitive)?.content ?: "running",
                exitCode = (o["exitCode"] as? JsonPrimitive)?.intOrNull,
            )
        }
    }
}

private suspend fun okhttp3.Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : okhttp3.Callback {
        override fun onFailure(call: okhttp3.Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
        override fun onResponse(call: okhttp3.Call, response: Response) { if (cont.isActive) cont.resume(response) else response.close() }
    })
}
