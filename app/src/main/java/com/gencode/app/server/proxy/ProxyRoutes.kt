package com.gencode.app.server.proxy

import com.gencode.app.core.api.AbortResponse
import com.gencode.app.core.api.ApiError
import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.PermissionReplyRequest
import com.gencode.app.core.api.PermissionReplyResponse
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.SessionListResponse
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onSubscription
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException

/** İstek işleyicisinin fırlattığı, doğrudan HTTP yanıtına çevrilen hata. */
internal class ApiFailure(
    val status: HttpStatusCode,
    val code: String,
    override val message: String,
    val retryAfterSeconds: Int? = null,
    val detail: String? = null,
) : RuntimeException(message)

private val ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,128}$")
private const val HEARTBEAT_MS = 15_000L

/**
 * GenCode'un sade API'si. Yalnızca korumalı (Bearer token) blok içinden çağrılır.
 *
 *   GET  /api/sessions              oturum listesi (?limit=&directory=&search=)
 *   POST /api/sessions              yeni oturum
 *   POST /api/sessions/{id}/prompt  yönerge gönder
 *   POST /api/sessions/{id}/abort   çalışanı durdur
 *   GET  /api/events                SSE olay akışı (?sessionId= ile tek oturuma süzülebilir)
 *   POST /api/permissions/{id}      izin isteğine onay/ret
 */
internal fun Route.proxyRoutes(proxy: ProxyDeps) {
    route("/api") {

        get("/sessions") {
            call.guarded(proxy) {
                val q = call.request.queryParameters
                val limit = q["limit"]?.let { it.toIntOrNull()?.takeIf { n -> n in 1..500 } ?: bad("limit 1 ile 500 arasında bir sayı olmalı.") }
                val directory = q["directory"]?.also { requireAbsolutePath(it) }
                val sessions = proxy.gateway.listSessions(limit = limit, directory = directory, search = q["search"]?.takeIf { it.isNotBlank() })
                call.respond(SessionListResponse(sessions))
            }
        }

        post("/sessions") {
            call.guarded(proxy) {
                val req = call.readBody(CreateSessionRequest.serializer(), default = CreateSessionRequest())
                req.directory?.let(::requireAbsolutePath)
                req.parentId?.let { validId(it, "parentId") }
                call.respond(HttpStatusCode.Created, proxy.gateway.createSession(req))
            }
        }

        post("/sessions/{id}/prompt") {
            call.guarded(proxy) {
                val id = validId(call.parameters["id"], "oturum kimliği")
                val req = call.readBody(PromptRequest.serializer(), default = null)
                if (req.text.isBlank()) bad("Yönerge metni boş olamaz.")
                // Yönerge OpenCode kuyruğuna alınır, yanıt /api/events akışıyla gelir: 202 Accepted.
                call.respond(HttpStatusCode.Accepted, proxy.gateway.prompt(id, req))
            }
        }

        post("/sessions/{id}/abort") {
            call.guarded(proxy) {
                val id = validId(call.parameters["id"], "oturum kimliği")
                call.respond(AbortResponse(aborted = proxy.gateway.abort(id)))
            }
        }

        post("/permissions/{id}") {
            call.guarded(proxy) {
                val permissionId = validId(call.parameters["id"], "izin kimliği")
                val req = call.readBody(PermissionReplyRequest.serializer(), default = null)
                val sessionId = proxy.hub.sessionIdForPermission(permissionId)
                    ?: req.sessionId?.let { validId(it, "sessionId") }
                    ?: proxy.gateway.listPendingPermissions().firstOrNull { it.permissionId == permissionId }?.sessionId
                    ?: throw ApiFailure(
                        HttpStatusCode.NotFound, "not_found",
                        "Bu izin isteği bulunamadı; zaten yanıtlanmış ya da zaman aşımına uğramış olabilir.",
                    )
                proxy.gateway.replyPermission(sessionId, permissionId, req.decision)
                call.respond(PermissionReplyResponse(permissionId, sessionId, req.decision))
            }
        }

        get("/events") {
            val sessionFilter = try {
                call.request.queryParameters["sessionId"]?.let { validId(it, "sessionId") }
            } catch (e: ApiFailure) {
                call.respondFailure(e)
                return@get
            }
            call.response.cacheControl(CacheControl.NoCache(null))
            call.response.header("X-Accel-Buffering", "no")
            call.respondBytesWriter(contentType = ContentType.Text.EventStream) {
                val events: Flow<String> = proxy.hub.events
                    // Abonelik kurulduktan SONRA ilk çerçeveyi gönder: araya giren olay kaçmasın.
                    .onSubscription {
                        emit(OpenCodeEventHub.Sequenced(0, GenCodeEvent.StreamReady(openCodeConnected = proxy.hub.connected.value)))
                    }
                    .filter { sessionFilter == null || it.event.sessionId == null || it.event.sessionId == sessionFilter }
                    .map { SseFrames.event(it.seq, it.event) }
                val heartbeats: Flow<String> = flow {
                    while (true) {
                        delay(HEARTBEAT_MS)
                        emit(SseFrames.HEARTBEAT)
                    }
                }
                // Kumanda bağlantıyı kapatınca yazma istisna fırlatır ve akış iptal olur.
                merge(events, heartbeats).collect { frame ->
                    writeStringUtf8(frame)
                    flush()
                }
            }
        }
    }
}

// ---- Hata yönetimi ---------------------------------------------------------------------------------

private fun bad(message: String): Nothing = throw ApiFailure(HttpStatusCode.BadRequest, "bad_request", message)

private fun validId(value: String?, what: String): String {
    if (value == null || !ID_PATTERN.matches(value)) bad("Geçersiz $what.")
    return value
}

private fun requireAbsolutePath(path: String) {
    if (!path.startsWith("/") || path.contains('\u0000')) bad("directory mutlak bir yol olmalı (ör. /root/proje).")
}

private suspend fun <T> ApplicationCall.readBody(serializer: KSerializer<T>, default: T?): T {
    val text = receiveText()
    if (text.isBlank()) return default ?: bad("İstek gövdesi (JSON) gerekli.")
    return try {
        GenCodeJson.instance.decodeFromString(serializer, text)
    } catch (e: SerializationException) {
        bad("Geçersiz JSON gövdesi: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}")
    } catch (e: IllegalArgumentException) {
        bad("Geçersiz JSON gövdesi: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}")
    }
}

private suspend fun ApplicationCall.respondFailure(f: ApiFailure) {
    f.retryAfterSeconds?.let { response.header(HttpHeaders.RetryAfter, it.toString()) }
    respond(f.status, ApiError(f.code, f.message, f.retryAfterSeconds, f.detail))
}

/** OpenCode hatalarını Türkçe, anlaşılır GenCode hata yanıtlarına çevirir. */
private suspend fun ApplicationCall.guarded(proxy: ProxyDeps, block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiFailure) {
        respondFailure(e)
    } catch (e: OpenCodeUnavailableException) {
        respondFailure(unavailable(proxy, e))
    } catch (e: OpenCodeAuthException) {
        // Parola uyuşmazlığı: OpenCode eski bir parolayla açık kalmış olabilir; yeniden başlatmayı dene.
        proxy.supervisor.requestRestart("parola reddedildi", force = true)
        respondFailure(
            ApiFailure(
                HttpStatusCode.BadGateway, "opencode_auth_failed",
                "OpenCode, GenCode'un parolasını reddetti. OpenCode yeniden başlatılıyor; birkaç saniye sonra tekrar dene.",
            ),
        )
    } catch (e: OpenCodeHttpException) {
        respondFailure(
            when (e.status) {
                400, 422 -> ApiFailure(HttpStatusCode.BadRequest, "bad_request", "OpenCode isteği kabul etmedi: ${e.message}", detail = e.tag)
                404 -> ApiFailure(HttpStatusCode.NotFound, "not_found", "OpenCode'da bulunamadı: ${e.message}", detail = e.tag)
                409 -> ApiFailure(HttpStatusCode.Conflict, "conflict", "İşlem şu an yapılamıyor: ${e.message}", detail = e.tag)
                503 -> unavailable(proxy, e)
                else -> ApiFailure(HttpStatusCode.BadGateway, "opencode_error", "OpenCode hata döndürdü (HTTP ${e.status}): ${e.message}", detail = e.tag)
            },
        )
    } catch (e: OpenCodeProtocolException) {
        respondFailure(
            ApiFailure(
                HttpStatusCode.BadGateway, "opencode_error",
                "OpenCode'dan beklenmeyen bir yanıt geldi. OpenCode sürümü GenCode ile uyumsuz olabilir.",
                detail = e.message,
            ),
        )
    }
}

/** OpenCode kapalı: yeniden başlatmayı dene (bloklamadan) ve duruma göre açıklayıcı 503 üret. */
private fun unavailable(proxy: ProxyDeps, cause: Exception): ApiFailure {
    val detail = cause.cause?.message ?: cause.message
    return when (val outcome = proxy.supervisor.requestRestart("istek başarısız")) {
        RestartOutcome.Started, RestartOutcome.InProgress -> ApiFailure(
            HttpStatusCode.ServiceUnavailable, "opencode_unavailable",
            "OpenCode şu anda çalışmıyor; otomatik olarak yeniden başlatılıyor. Birkaç saniye sonra tekrar dene.",
            retryAfterSeconds = 5, detail = detail,
        )
        is RestartOutcome.CoolingDown -> ApiFailure(
            HttpStatusCode.ServiceUnavailable, "opencode_unavailable",
            buildString {
                append("OpenCode çalışmıyor ve yeniden başlatılamadı")
                outcome.lastFailure?.let { append(" (").append(it).append(")") }
                append(". Tabletteki GenCode uygulamasından OpenCode'un durumunu kontrol et.")
            },
            retryAfterSeconds = outcome.retryInSeconds, detail = detail,
        )
    }
}
