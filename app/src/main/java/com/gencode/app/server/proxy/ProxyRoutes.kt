package com.gencode.app.server.proxy

import com.gencode.app.core.api.AbortResponse
import com.gencode.app.core.api.ApiError
import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.DiffScope
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.SessionDiffResponse
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.HistoryEntry
import com.gencode.app.core.api.FormReplyRequest
import com.gencode.app.core.api.FormReplyResponse
import com.gencode.app.core.api.PermissionReplyRequest
import com.gencode.app.core.api.PermissionReplyResponse
import com.gencode.app.core.api.ProviderListResponse
import com.gencode.app.core.api.SaveCredentialRequest
import com.gencode.app.core.api.SaveCredentialResponse
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.SessionListResponse
import com.gencode.app.server.models.AllProvidersExhaustedException
import com.gencode.app.server.models.ModelNotInListException
import com.gencode.app.server.models.modelRoutes
import com.gencode.app.server.team.InvalidTeamException
import com.gencode.app.server.team.TeamBusyException
import com.gencode.app.server.team.teamRoutes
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
import io.ktor.server.routing.delete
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
private const val MAX_API_KEY_CHARS = 4_096
private const val DEFAULT_HISTORY_LIMIT = 200

/**
 * GenCode'un sade API'si. Yalnızca korumalı (Bearer token) blok içinden çağrılır.
 *
 *   GET  /api/sessions              oturum listesi (?limit=&directory=&search=)
 *   POST /api/sessions              yeni oturum
 *   GET  /api/sessions/{id}/diff    yapay zekânın değiştirdiği dosyalar (?scope=session|turn)
 *   GET  /api/sessions/{id}/usage   bağlam doluluğu, token ve maliyet
 *   DELETE /api/sessions/{id}       oturumu sil
 *   GET  /api/sessions/{id}/messages oturum geçmişi (?limit=, varsayılan 200) + bekleyen soru/izinler
 *   POST /api/sessions/{id}/prompt  yönerge gönder
 *   POST /api/sessions/{id}/abort   çalışanı durdur
 *   GET  /api/events                SSE olay akışı (?sessionId= ile tek oturuma süzülebilir)
 *   POST /api/permissions/{id}      izin isteğine onay/ret
 *   POST /api/forms/{id}            yapay zekânın sorusuna yanıt / vazgeç
 *   GET  /api/providers             OpenCode sağlayıcıları
 *   POST /api/credentials           sağlayıcı için API anahtarı kaydet
 *   GET/PUT/POST /api/models...     sağlayıcı/model sırası ve geçiş durumu (bkz. [modelRoutes])
 *   GET/PUT/POST /api/team...       ekip: oturumlar arası aktarım (bkz. [teamRoutes])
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
                val withModel = proxy.models?.beforeCreate(req) ?: req
                call.respond(HttpStatusCode.Created, proxy.gateway.createSession(withModel))
            }
        }

        get("/sessions/{id}/messages") {
            call.guarded(proxy) {
                val id = validId(call.parameters["id"], "oturum kimliği")
                val limit = call.request.queryParameters["limit"]
                    ?.let { it.toIntOrNull()?.takeIf { n -> n in 1..500 } ?: bad("limit 1 ile 500 arasında bir sayı olmalı.") }
                    ?: DEFAULT_HISTORY_LIMIT
                val history = proxy.gateway.sessionHistory(id, limit)
                // Uygulama kapalıyken sorulan soru / izin istekleri mesaj geçmişinde yok: bekleyenleri sona ekle.
                val pending = pendingPrompts(proxy, id)
                call.respond(if (pending.isEmpty()) history else history.copy(entries = history.entries + pending))
            }
        }

        get("/sessions/{id}/diff") {
            call.guarded(proxy) {
                val id = validId(call.parameters["id"], "oturum kimliği")
                val scope = when (call.request.queryParameters["scope"]) {
                    null, "session" -> DiffScope.SESSION
                    "turn" -> DiffScope.TURN
                    else -> bad("scope 'session' ya da 'turn' olmalı.")
                }
                val files = proxy.gateway.sessionDiff(id, wholeSession = scope == DiffScope.SESSION)
                call.respond(SessionDiffResponse(id, scope, files))
            }
        }

        get("/sessions/{id}/usage") {
            call.guarded(proxy) {
                val id = validId(call.parameters["id"], "oturum kimliği")
                call.respond(proxy.gateway.sessionUsage(id))
            }
        }

        delete("/sessions/{id}") {
            call.guarded(proxy) {
                val id = validId(call.parameters["id"], "oturum kimliği")
                proxy.gateway.deleteSession(id)
                call.respond(HttpStatusCode.NoContent)
            }
        }

        post("/sessions/{id}/prompt") {
            call.guarded(proxy) {
                val id = validId(call.parameters["id"], "oturum kimliği")
                val req = call.readBody(PromptRequest.serializer(), default = null)
                if (req.text.isBlank()) bad("Yönerge metni boş olamaz.")
                // Sağlayıcı geçişi: aktif modeli uygula, yönergeyi kota hatasında yeniden göndermek için hatırla.
                val withModel = proxy.models?.beforePrompt(id, req) ?: req
                // Yönerge OpenCode kuyruğuna alınır, yanıt /api/events akışıyla gelir: 202 Accepted.
                call.respond(HttpStatusCode.Accepted, proxy.gateway.prompt(id, withModel))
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

        post("/forms/{id}") {
            call.guarded(proxy) {
                val formId = validId(call.parameters["id"], "soru kimliği")
                val req = call.readBody(FormReplyRequest.serializer(), default = null)
                val sessionId = proxy.hub.sessionIdForForm(formId)
                    ?: req.sessionId?.let { validId(it, "sessionId") }
                    ?: proxy.gateway.listPendingForms().firstOrNull { it.formId == formId }?.sessionId
                    ?: throw ApiFailure(
                        HttpStatusCode.NotFound, "not_found",
                        "Bu soru bulunamadı; zaten yanıtlanmış ya da iptal edilmiş olabilir.",
                    )
                if (req.cancel) {
                    proxy.gateway.cancelForm(sessionId, formId)
                } else {
                    proxy.gateway.replyForm(sessionId, formId, req.answer ?: bad("Yanıt (answer) gerekli."))
                }
                call.respond(FormReplyResponse(formId, sessionId, req.cancel))
            }
        }

        get("/providers") {
            call.guarded(proxy) { call.respond(ProviderListResponse(proxy.gateway.listProviders())) }
        }

        post("/credentials") {
            call.guarded(proxy) {
                val req = call.readBody(SaveCredentialRequest.serializer(), default = null)
                val providerId = validId(req.providerId, "sağlayıcı kimliği")
                val key = req.apiKey.trim()
                if (key.isEmpty()) bad("API anahtarı boş olamaz.")
                if (key.length > MAX_API_KEY_CHARS || key.any { it.isISOControl() }) bad("API anahtarı geçersiz.")
                val label = req.label?.trim()?.take(80)?.ifBlank { null }
                val integrationId = proxy.gateway.saveApiKey(providerId, key, label)
                call.respond(SaveCredentialResponse(providerId, integrationId))
            }
        }

        proxy.models?.let { modelRoutes(proxy, it) }
        proxy.team?.let { teamRoutes(proxy, it) }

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

/** Oturumda yanıt bekleyen sorular ve izin istekleri; alınamazsa boş (geçmişi bozmasın). */
private suspend fun pendingPrompts(proxy: ProxyDeps, sessionId: String): List<HistoryEntry> {
    val forms = try {
        proxy.gateway.listPendingForms().filter { it.sessionId == sessionId }
    } catch (e: CancellationException) {
        throw e
    } catch (_: OpenCodeException) {
        emptyList()
    }
    val permissions = try {
        proxy.gateway.listPendingPermissions().filter { it.sessionId == sessionId }
    } catch (e: CancellationException) {
        throw e
    } catch (_: OpenCodeException) {
        emptyList()
    }
    return (forms + permissions).map { HistoryEntry.Event(it) }
}

// ---- Hata yönetimi ---------------------------------------------------------------------------------

internal fun bad(message: String): Nothing = throw ApiFailure(HttpStatusCode.BadRequest, "bad_request", message)

private fun validId(value: String?, what: String): String {
    if (value == null || !ID_PATTERN.matches(value)) bad("Geçersiz $what.")
    return value
}

private fun requireAbsolutePath(path: String) {
    if (!path.startsWith("/") || path.contains('\u0000')) bad("directory mutlak bir yol olmalı (ör. /root/proje).")
}

internal suspend fun <T> ApplicationCall.readBody(serializer: KSerializer<T>, default: T?): T {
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
internal suspend fun ApplicationCall.guarded(proxy: ProxyDeps, block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiFailure) {
        respondFailure(e)
    } catch (e: AllProvidersExhaustedException) {
        val wait = e.earliestReopenAtMillis?.let { ((it - System.currentTimeMillis()) / 1000).coerceIn(1, Int.MAX_VALUE.toLong()).toInt() }
        respondFailure(ApiFailure(HttpStatusCode.ServiceUnavailable, "providers_exhausted", e.message, retryAfterSeconds = wait))
    } catch (e: TeamBusyException) {
        respondFailure(ApiFailure(HttpStatusCode.Conflict, "team_running", e.message ?: "Ekip çalışıyor."))
    } catch (e: InvalidTeamException) {
        respondFailure(ApiFailure(HttpStatusCode.BadRequest, "bad_request", e.message))
    } catch (e: ModelNotInListException) {
        respondFailure(ApiFailure(HttpStatusCode.NotFound, "not_found", "Bu model öncelik listesinde yok: ${e.key}"))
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
        RestartOutcome.Paused -> ApiFailure(
            HttpStatusCode.ServiceUnavailable, "server_stopped",
            "Sunucu uzaktan durduruldu. Kumandadan Sunucular ekranındaki Başlat düğmesine bas.",
            retryAfterSeconds = 10, detail = detail,
        )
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
                append(". Sunucudaki GenCode uygulamasından OpenCode'un durumunu kontrol et.")
            },
            retryAfterSeconds = outcome.retryInSeconds, detail = detail,
        )
    }
}
