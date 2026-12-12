package com.gencode.app.server.api

import com.gencode.app.core.api.PowerResponse
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerRoutesTest {

    private class FakePower : PowerControl {
        var stopped = false
        override suspend fun stop() = PowerResponse(PowerResponse.STOPPED, false).also { stopped = true }
        override suspend fun start() = PowerResponse(PowerResponse.RUNNING, true).also { stopped = false }
        override suspend fun state() = PowerResponse(if (stopped) PowerResponse.STOPPED else PowerResponse.RUNNING, !stopped)
        override fun isPaused() = stopped
    }

    private fun deps(power: PowerControl?) = ApiDeps(
        token = "secret-token",
        version = "test",
        deviceName = "Test",
        startedAtMillis = 0,
        snapshot = { OpenCodeSnapshot(running = true, activeModel = null) },
        power = power,
    )

    @Test
    fun power_withoutToken_is401() = testApplication {
        application { gencodeModule(deps(FakePower())) }
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/power/stop").status)
    }

    @Test
    fun stopThenStart_roundTrips() = testApplication {
        val fake = FakePower()
        application { gencodeModule(deps(fake)) }
        val auth = { b: io.ktor.client.request.HttpRequestBuilder -> b.header(HttpHeaders.Authorization, "Bearer secret-token") }

        val stop = client.post("/api/power/stop") { auth(this) }
        assertEquals(HttpStatusCode.OK, stop.status)
        assertTrue(stop.bodyAsText().contains("\"state\":\"stopped\""))
        assertTrue(client.get("/api/power") { auth(this) }.bodyAsText().contains("stopped"))

        val start = client.post("/api/power/start") { auth(this) }
        assertTrue(start.bodyAsText().contains("\"state\":\"running\""))
    }

    @Test
    fun restart_unpausesAndStatusReportsPaused() = testApplication {
        val fake = FakePower()
        application { gencodeModule(deps(fake)) }
        val auth = { b: io.ktor.client.request.HttpRequestBuilder -> b.header(HttpHeaders.Authorization, "Bearer secret-token") }

        client.post("/api/power/stop") { auth(this) }
        assertTrue(client.get("/status") { auth(this) }.bodyAsText().contains("\"paused\":true"))

        val restart = client.post("/api/power/restart") { auth(this) }
        assertEquals(HttpStatusCode.OK, restart.status)
        assertTrue(restart.bodyAsText().contains("\"state\":\"running\""))
        assertTrue(client.get("/status") { auth(this) }.bodyAsText().contains("\"paused\":false"))
    }

    @Test
    fun withoutPowerControl_routesDoNotExist() = testApplication {
        application { gencodeModule(deps(null)) }
        val r = client.post("/api/power/stop") { header(HttpHeaders.Authorization, "Bearer secret-token") }
        assertEquals(HttpStatusCode.NotFound, r.status)
    }
}
