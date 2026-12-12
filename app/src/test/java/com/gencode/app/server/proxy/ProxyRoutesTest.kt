package com.gencode.app.server.proxy

import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.server.api.ApiDeps
import com.gencode.app.server.api.OpenCodeSnapshot
import com.gencode.app.server.api.gencodeModule
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyRoutesTest {
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val gateway = FakeGateway()
    private val launcher = FakeLauncher()
    private val supervisor = OpenCodeSupervisor(launcher, scope)
    private val hub = OpenCodeEventHub(FakeSource(), gateway, supervisor)
    private val deps = ApiDeps(
        token = "t", version = "test", deviceName = "d", startedAtMillis = 0,
        snapshot = { OpenCodeSnapshot(true, null) },
        proxy = ProxyDeps(gateway, hub, supervisor),
    )

    @After fun tearDown() = scope.cancel()

    private fun api(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { gencodeModule(deps) }
        block()
    }

    private suspend fun ApplicationTestBuilder.post(path: String, body: String? = null, auth: Boolean = true) =
        client.post(path) {
            if (auth) header(HttpHeaders.Authorization, "Bearer t")
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }

    @Test
    fun apiRequiresToken() = api {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/sessions").status)
        assertEquals(HttpStatusCode.Unauthorized, post("/api/sessions", "{}", auth = false).status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/events").status)
    }

    @Test
    fun listSessions() = api {
        gateway.sessions = { listOf(com.gencode.app.core.api.SessionInfo(id = "ses_1", title = "T")) }
        val r = client.get("/api/sessions") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.bodyAsText().contains("\"id\":\"ses_1\""))
    }

    @Test
    fun sessionHistoryIncludesPendingPromptsOfThatSession() = api {
        gateway.history = { id, limit ->
            com.gencode.app.core.api.SessionHistoryResponse(
                id, listOf(com.gencode.app.core.api.HistoryEntry.User("msg_1", "merhaba limit=$limit")),
            )
        }
        gateway.pendingForms = listOf(
            com.gencode.app.core.api.GenCodeEvent.FormAsked("frm_1", "ses_1", "Soru"),
            com.gencode.app.core.api.GenCodeEvent.FormAsked("frm_2", "ses_baska", "Başka"),
        )
        val r = client.get("/api/sessions/ses_1/messages?limit=20") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(HttpStatusCode.OK, r.status)
        val body = com.gencode.app.core.api.GenCodeJson.instance.decodeFromString(
            com.gencode.app.core.api.SessionHistoryResponse.serializer(), r.bodyAsText(),
        )
        assertEquals("ses_1", body.sessionId)
        assertEquals(com.gencode.app.core.api.HistoryEntry.User("msg_1", "merhaba limit=20"), body.entries[0])
        val form = (body.entries[1] as com.gencode.app.core.api.HistoryEntry.Event).event
        assertEquals("frm_1", (form as com.gencode.app.core.api.GenCodeEvent.FormAsked).formId)
        assertEquals(2, body.entries.size)
    }

    @Test
    fun sessionHistoryRejectsBadLimit() = api {
        val r = client.get("/api/sessions/ses_1/messages?limit=9999") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(HttpStatusCode.BadRequest, r.status)
    }

    @Test
    fun sessionDiffDefaultsToWholeSession() = api {
        var whole: Boolean? = null
        gateway.diffs = { _, w -> whole = w; listOf(com.gencode.app.core.api.FileChange("a.kt", additions = 2)) }
        val r = client.get("/api/sessions/ses_1/diff") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals(true, whole)
        assertTrue(r.bodyAsText().contains("\"scope\":\"session\""))
        client.get("/api/sessions/ses_1/diff?scope=turn") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(false, whole)
        val bad = client.get("/api/sessions/ses_1/diff?scope=x") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(HttpStatusCode.BadRequest, bad.status)
    }

    @Test
    fun listSessionsRejectsBadLimit() = api {
        val r = client.get("/api/sessions?limit=0") { header(HttpHeaders.Authorization, "Bearer t") }
        assertEquals(HttpStatusCode.BadRequest, r.status)
    }

    @Test
    fun createSessionAcceptsEmptyBody() = api {
        val r = post("/api/sessions")
        assertEquals(HttpStatusCode.Created, r.status)
        assertTrue(r.bodyAsText().contains("ses_new"))
    }

    @Test
    fun createSessionRejectsRelativeDirectory() = api {
        assertEquals(HttpStatusCode.BadRequest, post("/api/sessions", """{"directory":"proje"}""").status)
    }

    @Test
    fun promptIsAcceptedAndForwarded() = api {
        val r = post("/api/sessions/ses_1/prompt", """{"text":"merhaba"}""")
        assertEquals(HttpStatusCode.Accepted, r.status)
        assertTrue(r.bodyAsText().contains("msg_1"))
        assertEquals("ses_1" to "merhaba", gateway.prompted.single().let { it.first to it.second.text })
    }

    @Test
    fun blankPromptIsRejectedInTurkish() = api {
        val r = post("/api/sessions/ses_1/prompt", """{"text":"  "}""")
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertTrue(r.bodyAsText().contains("boş olamaz"))
    }

    @Test
    fun malformedJsonIs400() = api {
        assertEquals(HttpStatusCode.BadRequest, post("/api/sessions/ses_1/prompt", "{bozuk").status)
    }

    @Test
    fun suspiciousSessionIdIs400() = api {
        assertEquals(HttpStatusCode.BadRequest, post("/api/sessions/a.b/prompt", """{"text":"x"}""").status)
        assertTrue(gateway.prompted.isEmpty())
    }

    @Test
    fun abortReportsResult() = api {
        gateway.abortResult = false
        val r = post("/api/sessions/ses_1/abort")
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.bodyAsText().contains("\"aborted\":false"))
    }

    @Test
    fun openCodeDownGives503WithRetryAfterAndTurkishMessage() = api {
        gateway.promptFailure = OpenCodeUnavailableException()
        val r = post("/api/sessions/ses_1/prompt", """{"text":"x"}""")
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
        assertEquals("5", r.headers[HttpHeaders.RetryAfter])
        val body = r.bodyAsText()
        assertTrue(body, body.contains("opencode_unavailable"))
        assertTrue(body, body.contains("yeniden başlatılıyor"))
        // otomatik yeniden başlatma denendi
        awaitUntil { launcher.starts.get() >= 1 }
    }

    @Test
    fun upstreamNotFoundIs404() = api {
        gateway.promptFailure = OpenCodeHttpException(404, "SessionNotFoundError", "oturum yok")
        assertEquals(HttpStatusCode.NotFound, post("/api/sessions/ses_1/prompt", """{"text":"x"}""").status)
    }

    @Test
    fun permissionReplyUsesSessionFromBodyHint() = api {
        val r = post("/api/permissions/per_1", """{"decision":"once","sessionId":"ses_7"}""")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals(Triple("ses_7", "per_1", PermissionDecision.ONCE), gateway.replies.single())
    }

    @Test
    fun permissionReplyFindsSessionInPendingList() = api {
        gateway.pending = listOf(com.gencode.app.core.api.GenCodeEvent.PermissionAsked("per_2", "ses_3", "edit"))
        assertEquals(HttpStatusCode.OK, post("/api/permissions/per_2", """{"decision":"reject"}""").status)
        assertEquals("ses_3", gateway.replies.single().first)
    }

    @Test
    fun unknownPermissionIs404() = api {
        val r = post("/api/permissions/per_x", """{"decision":"once"}""")
        assertEquals(HttpStatusCode.NotFound, r.status)
        assertTrue(gateway.replies.isEmpty())
    }

    @Test
    fun invalidDecisionIs400() = api {
        assertEquals(HttpStatusCode.BadRequest, post("/api/permissions/per_1", """{"decision":"belki"}""").status)
    }
}
