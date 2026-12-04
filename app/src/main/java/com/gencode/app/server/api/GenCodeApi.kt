package com.gencode.app.server.api

import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import com.gencode.app.server.files.FileDeps
import com.gencode.app.server.files.fileRoutes
import com.gencode.app.server.proxy.ProxyDeps
import com.gencode.app.server.proxy.proxyRoutes
import io.ktor.server.plugins.origin
import java.security.MessageDigest
import kotlinx.serialization.json.Json

/** Korumalı uçların kimlik doğrulama sağlayıcısının adı. */
const val AUTH_BEARER = "gencode-bearer"

/** API'nin dış dünyaya bağımlılıkları (Android'siz test edilebilsin diye arayüzlenmiştir). */
class ApiDeps(
    val token: String,
    val version: String,
    val deviceName: String,
    val startedAtMillis: Long,
    val clock: () -> Long = System::currentTimeMillis,
    val snapshot: suspend () -> OpenCodeSnapshot,
    val log: (String) -> Unit = {},
    /** OpenCode proxy katmanı (/api/...). Null ise yalnızca /health ve /status vardır. */
    val proxy: ProxyDeps? = null,
    /** Dosya API'si (/api/files...). Null ise bu uçlar yoktur. */
    val files: FileDeps? = null,
    /**
     * Geçerli token'ı her istekte okur. Çalışırken token yenilenirse eskisi anında geçersiz olur.
     * Varsayılan: sabit [token].
     */
    val tokenProvider: () -> String = { token },
) {
    init {
        require(token.isNotEmpty()) { "Token boş olamaz" }
    }
}

/**
 * GenCode API modülü.
 *
 * Güvenli varsayılan: yalnızca [publicRoutes] içindekiler herkese açıktır; yeni her uç
 * [protectedRoutes] altına eklenir ve otomatik olarak Bearer token ister.
 * Yapı, ktor-samples/httpbin örneğindeki `bearer("...") { authenticate { ... } }` kurulumundan
 * uyarlanmıştır (orada her token kabul ediliyordu; burada sabit zamanlı karşılaştırma yapılır).
 */
fun Application.gencodeModule(deps: ApiDeps) {
    install(ContentNegotiation) {
        json(Json { encodeDefaults = true; explicitNulls = true })
    }
    install(requestLogPlugin(deps.log))
    install(Authentication) {
        bearer(AUTH_BEARER) {
            realm = "GenCode"
            authenticate { credential ->
                if (tokensEqual(credential.token, deps.tokenProvider())) UserIdPrincipal("gencode-client") else null
            }
        }
    }
    routing {
        publicRoutes(deps)
        authenticate(AUTH_BEARER) { protectedRoutes(deps) }
    }
}

private fun Route.publicRoutes(deps: ApiDeps) {
    get("/health") { call.respond(HealthResponse(status = "ok", version = deps.version)) }
}

private fun Route.protectedRoutes(deps: ApiDeps) {
    get("/status") {
        val snap = deps.snapshot()
        call.respond(
            StatusResponse(
                openCodeRunning = snap.running,
                activeModel = snap.activeModel,
                deviceName = deps.deviceName,
                version = deps.version,
                uptimeSeconds = ((deps.clock() - deps.startedAtMillis) / 1000).coerceAtLeast(0),
            ),
        )
    }
    deps.proxy?.let { proxyRoutes(it) }
    deps.files?.let { fileRoutes(it) }
}

/** Zamanlama sızıntısına karşı sabit zamanlı karşılaştırma. */
internal fun tokensEqual(provided: String, expected: String): Boolean =
    MessageDigest.isEqual(provided.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))

/** Her yanıt için tek satır log: "<ip> GET /status → 401". Başlıklar (Authorization) asla yazılmaz. */
private fun requestLogPlugin(log: (String) -> Unit) = createApplicationPlugin("GenCodeRequestLog") {
    on(ResponseSent) { call ->
        log("${call.request.origin.remoteHost} ${call.request.httpMethod.value} ${call.request.path()} → ${call.response.status()?.value ?: "?"}")
    }
}
