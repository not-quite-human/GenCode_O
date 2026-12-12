package com.gencode.app.server.team

import com.gencode.app.core.api.TeamConfig
import com.gencode.app.core.api.TeamStartRequest
import com.gencode.app.server.proxy.ProxyDeps
import com.gencode.app.server.proxy.bad
import com.gencode.app.server.proxy.guarded
import com.gencode.app.server.proxy.readBody
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put

/** Sağlayıcı/model kimliği: bkz. ModelRoutes. */
private val MODEL_PART = Regex("^[A-Za-z0-9._:/@+-]{1,200}$")
private const val MAX_ROLE_CHARS = 60
private const val MAX_INSTRUCTIONS_CHARS = 2_000
private const val MAX_STOP_WORD_CHARS = 40
private const val MAX_PROMPT_CHARS = 20_000

/**
 * Ekip (oturumlar arası aktarım) uçları (`/api` altında, Bearer token korumalı):
 *
 *   GET  /api/team         ayar + durum + oturumlar arasında giden mesajlar
 *   PUT  /api/team         ayarı kaydet ({members, maxRounds, stopWord, directory?}); çalışırken 409
 *   POST /api/team/start   ilk yönergeyle başlat ({prompt, config?}); çalışırken 409
 *   POST /api/team/stop    durdur (çalışan oturum da kesilir)
 *
 * Canlı izleme: `/api/events` akışındaki `team.updated` olayı geldiğinde `GET /api/team` okunur.
 */
internal fun Route.teamRoutes(proxy: ProxyDeps, relay: TeamRelay) {

    get("/team") {
        call.guarded(proxy) { call.respond(relay.snapshot()) }
    }

    put("/team") {
        call.guarded(proxy) {
            val req = call.readBody(TeamConfig.serializer(), default = null)
            call.respond(relay.setConfig(validTeam(req)))
        }
    }

    post("/team/start") {
        call.guarded(proxy) {
            val req = call.readBody(TeamStartRequest.serializer(), default = null)
            val prompt = req.prompt.trim()
            if (prompt.isEmpty()) bad("İlk yönerge boş olamaz.")
            if (prompt.length > MAX_PROMPT_CHARS) bad("İlk yönerge en fazla $MAX_PROMPT_CHARS karakter olabilir.")
            call.respond(relay.start(prompt, req.config?.let(::validTeam)))
        }
    }

    post("/team/stop") {
        call.guarded(proxy) { call.respond(relay.stop()) }
    }
}

/** Ayarı denetler ve metinleri kırpar. Hatalıysa 400. */
internal fun validTeam(c: TeamConfig): TeamConfig {
    if (c.members.size < TeamConfig.MIN_MEMBERS || c.members.size > TeamConfig.MAX_MEMBERS) {
        bad("Ekipte ${TeamConfig.MIN_MEMBERS} ile ${TeamConfig.MAX_MEMBERS} arasında üye olmalı.")
    }
    if (c.maxRounds !in 1..TeamConfig.MAX_ROUNDS_LIMIT) bad("Döngü sınırı 1 ile ${TeamConfig.MAX_ROUNDS_LIMIT} arasında olmalı.")
    val stopWord = c.stopWord.trim()
    if (stopWord.isEmpty() || stopWord.length > MAX_STOP_WORD_CHARS || stopWord.any { it.isISOControl() }) {
        bad("Bitiş sözcüğü 1 ile $MAX_STOP_WORD_CHARS karakter arasında olmalı.")
    }
    val directory = c.directory?.trim()?.ifEmpty { null }
    if (directory != null && (!directory.startsWith("/") || '\u0000' in directory)) {
        bad("directory mutlak bir yol olmalı (ör. /root/proje).")
    }
    val members = c.members.mapIndexed { i, m ->
        val role = m.role.trim()
        if (role.isEmpty()) bad("${i + 1}. üyenin rolü boş olamaz.")
        if (role.length > MAX_ROLE_CHARS) bad("Rol adı en fazla $MAX_ROLE_CHARS karakter olabilir.")
        m.model?.let { ref ->
            if (!MODEL_PART.matches(ref.providerId) || '/' in ref.providerId) bad("Geçersiz sağlayıcı kimliği: ${ref.providerId}")
            if (!MODEL_PART.matches(ref.modelId)) bad("Geçersiz model kimliği: ${ref.modelId}")
            ref.variant?.let { if (!MODEL_PART.matches(it)) bad("Geçersiz varyant: $it") }
        }
        m.copy(
            role = role,
            instructions = m.instructions?.trim()?.take(MAX_INSTRUCTIONS_CHARS)?.ifEmpty { null },
        )
    }
    return c.copy(members = members, stopWord = stopWord, directory = directory)
}
