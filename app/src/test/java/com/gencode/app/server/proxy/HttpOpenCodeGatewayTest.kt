package com.gencode.app.server.proxy

import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.PromptRequest
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpOpenCodeGatewayTest {

    private val requests = mutableListOf<HttpRequestData>()
    private val bodies = mutableListOf<String>()

    private fun gateway(handler: MockRequestHandleScope.(HttpRequestData) -> io.ktor.client.request.HttpResponseData): HttpOpenCodeGateway {
        val engine = MockEngine { req ->
            requests += req
            bodies += String(req.body.toByteArray())
            this.handler(req)
        }
        return HttpOpenCodeGateway(OpenCodeHttp.client(engine), OpenCodeEndpoint("http://127.0.0.1:4096/", "pw"))
    }

    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

    private val sessionJson = """{"data":{"id":"ses_1","projectID":"p1","title":"Deneme","cost":0.5,
        "model":{"id":"m","providerID":"prov"},"time":{"created":10,"updated":20},"location":{"directory":"/root/proje"}}}"""

    @Test
    fun createSessionSendsBasicAuthAndMapsResponse() = runBlocking {
        val gw = gateway { json(sessionJson) }
        val s = gw.createSession(CreateSessionRequest(title = "Deneme", directory = "/root/proje", model = ModelRef("prov", "m")))

        val req = requests.single()
        assertEquals(HttpMethod.Post, req.method)
        assertEquals("/api/session", req.url.encodedPath)
        val expected = "Basic " + Base64.getEncoder().encodeToString("opencode:pw".toByteArray())
        assertEquals(expected, req.headers[HttpHeaders.Authorization])
        assertTrue(bodies.single(), bodies.single().contains("\"providerID\":\"prov\""))
        assertTrue(bodies.single(), bodies.single().contains("\"directory\":\"/root/proje\""))

        assertEquals("ses_1", s.id)
        assertEquals("/root/proje", s.directory)
        assertEquals(ModelRef("prov", "m"), s.model)
        assertEquals(20L, s.updatedAt)
    }

    @Test
    fun listSessionsPassesQueryAndSkipsBadItems() = runBlocking {
        val gw = gateway { json("""{"data":[{"id":"ses_a","time":{"created":1,"updated":2}},{"x":1}],"cursor":{}}""") }
        val list = gw.listSessions(limit = 5, directory = "/root", search = null)
        assertEquals(listOf("ses_a"), list.map { it.id })
        assertEquals("5", requests.single().url.parameters["limit"])
        assertEquals("/root", requests.single().url.parameters["directory"])
    }

    @Test
    fun promptWithModelSwitchesModelFirst() = runBlocking {
        val gw = gateway { req ->
            if (req.url.encodedPath.endsWith("/model")) respond("", HttpStatusCode.NoContent)
            else json("""{"data":{"id":"msg_42","sessionID":"ses_1","type":"user"}}""")
        }
        val r = gw.prompt("ses_1", PromptRequest("selam", model = ModelRef("prov", "m")))
        assertEquals(listOf("/api/session/ses_1/model", "/api/session/ses_1/prompt"), requests.map { it.url.encodedPath })
        assertTrue(bodies[1], bodies[1].contains("\"text\":\"selam\""))
        assertEquals("msg_42", r.messageId)
    }

    @Test
    fun abortReadsInterruptedFlag() = runBlocking {
        val gw = gateway { json("""{"interrupted":true}""") }
        assertTrue(gw.abort("ses_1"))
        assertEquals("/api/session/ses_1/interrupt", requests.single().url.encodedPath)
    }

    @Test
    fun replyPermissionUsesSessionScopedPath() = runBlocking {
        val gw = gateway { respond("", HttpStatusCode.NoContent) }
        gw.replyPermission("ses_1", "per_1", PermissionDecision.ALWAYS)
        assertEquals("/api/session/ses_1/permission/per_1/reply", requests.single().url.encodedPath)
        assertTrue(bodies.single(), bodies.single().contains("\"decision\":\"always\""))
    }

    @Test
    fun pendingPermissionsAreMapped() = runBlocking {
        val gw = gateway { json("""{"data":[{"id":"per_1","sessionID":"ses_1","action":"bash","resources":["ls"]}]}""") }
        val p = gw.listPendingPermissions().single()
        assertEquals("per_1", p.permissionId)
        assertEquals(listOf("ls"), p.resources)
    }

    @Test(expected = OpenCodeAuthException::class)
    fun unauthorizedBecomesAuthException(): Unit = runBlocking {
        gateway { json("""{"_tag":"UnauthorizedError","message":"x"}""", HttpStatusCode.Unauthorized) }.abort("ses_1")
        Unit
    }

    @Test
    fun errorBodyMessageAndTagAreKept() = runBlocking {
        val gw = gateway { json("""{"_tag":"SessionNotFoundError","message":"yok"}""", HttpStatusCode.NotFound) }
        try {
            gw.abort("ses_x")
            throw AssertionError("istisna bekleniyordu")
        } catch (e: OpenCodeHttpException) {
            assertEquals(404, e.status)
            assertEquals("SessionNotFoundError", e.tag)
            assertEquals("yok", e.message)
        }
    }

    @Test(expected = OpenCodeUnavailableException::class)
    fun connectionRefusedBecomesUnavailable(): Unit = runBlocking {
        gateway { throw java.net.ConnectException("refused") }.abort("ses_1")
        Unit
    }

    @Test(expected = OpenCodeProtocolException::class)
    fun unexpectedShapeIsProtocolError(): Unit = runBlocking {
        gateway { json("""{"data":"şu liste değil"}""") }.listSessions()
        Unit
    }
}
