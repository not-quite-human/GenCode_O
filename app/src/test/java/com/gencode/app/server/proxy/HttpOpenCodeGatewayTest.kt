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
    fun sessionHistoryAsksNewestFirstAndMaps() = runBlocking {
        val gw = gateway {
            json(
                """{"data":[{"id":"msg_2","type":"assistant","time":{"created":2},"content":[{"type":"text","text":"selam"}]},
                   {"id":"msg_1","type":"user","text":"merhaba","time":{"created":1}}],
                   "cursor":{"previous":null,"next":"c2"}}""",
            )
        }
        val h = gw.sessionHistory("ses_1", 50)
        val req = requests.single()
        assertEquals("/api/session/ses_1/message", req.url.encodedPath)
        assertEquals("50", req.url.parameters["limit"])
        assertEquals("desc", req.url.parameters["order"])
        assertTrue(h.hasMore)
        assertEquals(com.gencode.app.core.api.HistoryEntry.User("msg_1", "merhaba", 1), h.entries.first())
        assertEquals(2, h.entries.size)
    }

    @Test
    fun sessionDiffForWholeSessionUsesFirstAndLastPrompt() = runBlocking {
        val gw = gateway { req ->
            when {
                req.url.encodedPath.endsWith("/message") && req.url.parameters["order"] == "asc" ->
                    json("""{"data":[{"id":"msg_first","type":"user","text":"a","time":{"created":1}}],"cursor":{}}""")
                req.url.encodedPath.endsWith("/message") ->
                    json("""{"data":[{"id":"msg_last","type":"user","text":"b","time":{"created":9}}],"cursor":{}}""")
                else -> json(
                    """{"data":[{"file":"src/a.kt","patch":"@@ -1 +1 @@\n-x\n+y","additions":1,"deletions":1,"status":"modified"},
                       {"patch":"bozuk"}]}""",
                )
            }
        }
        val files = gw.sessionDiff("ses_1", wholeSession = true)
        val diffReq = requests.last()
        assertEquals("/api/session/ses_1/diff", diffReq.url.encodedPath)
        assertEquals("msg_first", diffReq.url.parameters["from"])
        assertEquals("msg_last", diffReq.url.parameters["to"])
        assertEquals("user", requests.first().url.parameters["type"])
        assertEquals(listOf("src/a.kt"), files.map { it.path })
        assertEquals(1, files.single().additions)
    }

    @Test
    fun sessionDiffForTurnUsesDefaults() = runBlocking {
        val gw = gateway { json("""{"data":[]}""") }
        assertTrue(gw.sessionDiff("ses_1", wholeSession = false).isEmpty())
        val req = requests.single()
        assertEquals(null, req.url.parameters["from"])
        assertEquals("3", req.url.parameters["context"])
    }

    @Test
    fun sessionUsageCombinesSessionAndContextWindow() = runBlocking {
        val gw = gateway { req ->
            if (req.url.encodedPath.endsWith("/context/usage")) {
                json("""{"data":{"window":{"measured":1200,"limit":128000,"lastOutput":1,"lastReasoning":0,"model":{"id":"m2","providerID":"p"}}}}""")
            } else {
                json("""{"data":{"id":"ses_1","cost":0.25,"tokens":{"input":10,"output":5,"reasoning":1,"cache":{"read":3,"write":2}},"time":{"created":1,"updated":2}}}""")
            }
        }
        val u = gw.sessionUsage("ses_1")
        assertEquals(1200L, u.contextTokens)
        assertEquals(128000L, u.contextLimit)
        assertEquals(0.25, u.cost!!, 0.0)
        assertEquals(21L, u.tokens!!.total)
        assertEquals("m2", u.model!!.modelId)
    }

    @Test
    fun sessionUsageSurvivesMissingExperimentalEndpoint() = runBlocking {
        val gw = gateway { req ->
            if (req.url.encodedPath.endsWith("/context/usage")) json("""{"message":"yok"}""", HttpStatusCode.NotFound)
            else json("""{"data":{"id":"ses_1","cost":1.5,"tokens":{"input":1,"output":1,"reasoning":0,"cache":{"read":0,"write":0}}}}""")
        }
        val u = gw.sessionUsage("ses_1")
        assertEquals(null, u.contextLimit)
        assertEquals(1.5, u.cost!!, 0.0)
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
