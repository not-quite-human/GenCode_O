package com.gencode.app.server.api

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class GenCodeApiTest {

    private val deps = ApiDeps(
        token = "secret-token",
        version = "0.1.0-test",
        deviceName = "Test Tablet",
        startedAtMillis = 0,
        clock = { 5_000 },
        snapshot = { OpenCodeSnapshot(running = true, activeModel = "provider/model-x") },
    )

    @Test
    fun health_isPublic() = testApplication {
        application { gencodeModule(deps) }
        val r = client.get("/health")
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.bodyAsText().contains("0.1.0-test"))
    }

    @Test
    fun status_withoutToken_is401() = testApplication {
        application { gencodeModule(deps) }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/status").status)
    }

    @Test
    fun status_withWrongToken_is401() = testApplication {
        application { gencodeModule(deps) }
        val r = client.get("/status") { header(HttpHeaders.Authorization, "Bearer nope") }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
    }

    @Test
    fun status_withWrongScheme_is401() = testApplication {
        application { gencodeModule(deps) }
        val r = client.get("/status") { header(HttpHeaders.Authorization, "Basic secret-token") }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
    }

    @Test
    fun status_withValidToken_returnsStatus() = testApplication {
        application { gencodeModule(deps) }
        val r = client.get("/status") { header(HttpHeaders.Authorization, "Bearer secret-token") }
        assertEquals(HttpStatusCode.OK, r.status)
        val body = r.bodyAsText()
        assertTrue(body, body.contains("\"openCodeRunning\":true"))
        assertTrue(body, body.contains("provider/model-x"))
        assertTrue(body, body.contains("Test Tablet"))
        assertTrue(body, body.contains("\"uptimeSeconds\":5"))
    }

    @Test
    fun unknownRoute_isNotPublic() = testApplication {
        application { gencodeModule(deps) }
        // Var olmayan yol 404 döner ama token sızdırmaz / açık uç oluşturmaz.
        assertEquals(HttpStatusCode.NotFound, client.get("/nope").status)
    }

    @Test
    fun tokensEqual_isExactMatch() {
        assertTrue(tokensEqual("abc", "abc"))
        assertFalse(tokensEqual("abc", "abd"))
        assertFalse(tokensEqual("abc", "abcd"))
        assertFalse(tokensEqual("", "abc"))
    }
}

class GenCodeApiTokenRotationTest {
    @Test
    fun rotatedTokenInvalidatesOldOneImmediately() = testApplication {
        var current = "old-token"
        application {
            gencodeModule(
                ApiDeps(
                    token = current, version = "t", deviceName = "d", startedAtMillis = 0,
                    snapshot = { OpenCodeSnapshot(running = false, activeModel = null) },
                    tokenProvider = { current },
                ),
            )
        }
        suspend fun status(token: String) =
            client.get("/status") { header(HttpHeaders.Authorization, "Bearer $token") }.status
        assertEquals(HttpStatusCode.OK, status("old-token"))
        current = "new-token"
        assertEquals(HttpStatusCode.Unauthorized, status("old-token"))
        assertEquals(HttpStatusCode.OK, status("new-token"))
    }
}
