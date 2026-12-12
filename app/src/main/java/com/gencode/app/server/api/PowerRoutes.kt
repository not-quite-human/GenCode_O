package com.gencode.app.server.api

import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.PowerResponse
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** Sunucunun uzaktan aç/kapa işlemleri. Gerçek iş serviste ([com.gencode.app.server.service.GenCodeServerService]) yapılır. */
interface PowerControl {
    /** OpenCode'u ve izlemeyi durdurur; Ktor açık kalır ki kumanda geri açabilsin. */
    suspend fun stop(): PowerResponse

    /** OpenCode'u başlatır ve izlemeyi sürdürür. */
    suspend fun start(): PowerResponse

    suspend fun state(): PowerResponse

    /** OpenCode'u kapatıp yeniden açar; uzaktan durdurulmuşsa bu durumu da kaldırır. */
    suspend fun restart(): PowerResponse {
        stop()
        return start()
    }

    /** Kumandadan "durdur" denildiyse true. */
    fun isPaused(): Boolean = false
}

internal fun Route.powerRoutes(power: PowerControl) {
    get(ApiPaths.POWER) { call.respond(power.state()) }
    post(ApiPaths.POWER_STOP) { call.respond(power.stop()) }
    post(ApiPaths.POWER_START) { call.respond(power.start()) }
    post(ApiPaths.POWER_RESTART) { call.respond(power.restart()) }
}
