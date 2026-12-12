package com.gencode.app.server.team

import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.SessionInfo
import com.gencode.app.core.api.TeamConfig
import com.gencode.app.core.api.TeamMember
import com.gencode.app.core.api.TeamRunState
import com.gencode.app.core.api.TeamStatus
import com.gencode.app.server.api.ApiDeps
import com.gencode.app.server.api.OpenCodeSnapshot
import com.gencode.app.server.api.gencodeModule
import com.gencode.app.server.proxy.FakeGateway
import com.gencode.app.server.proxy.FakeLauncher
import com.gencode.app.server.proxy.FakeSource
import com.gencode.app.server.proxy.OpenCodeEventHub
import com.gencode.app.server.proxy.OpenCodeSupervisor
import com.gencode.app.server.proxy.ProxyDeps
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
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

class TeamRoutesTest {
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val gateway = FakeGateway().apply {
        var n = 0
        createSession = { SessionInfo(id = "ses_${++n}", title = it.title) }
    }
    private val supervisor = OpenCodeSupervisor(FakeLauncher(), scope)
    private val hub = OpenCodeEventHub(FakeSource(), gateway, supervisor)
    private val store = InMemoryTeamStore()
    private val relay = TeamRelay(store, gateway, hub::publish)
    private val deps = ApiDeps(
        token = "t", version = "test", deviceName = "d", startedAtMillis = 0,
        snapshot = { OpenCodeSnapshot(true, null) },
        proxy = ProxyDeps(gateway, hub, supervisor, team = relay),
    )

    @After fun tearDown() = scope.cancel()

    private fun api(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { gencodeModule(deps) }
        block()
    }

    private suspend fun ApplicationTestBuilder.send(method: String, path: String, body: String? = null, auth: Boolean = true): HttpResponse {
        val configure: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {
            if (auth) header(HttpHeaders.Authorization, "Bearer t")
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        return when (method) {
            "GET" -> client.get(path, configure)
            "PUT" -> client.put(path, configure)
            else -> client.post(path, configure)
        }
    }

    private fun status(r: String) = GenCodeJson.instance.decodeFromString(TeamStatus.serializer(), r)

    private val twoMembers = """{"members":[{"role":" Kod yazan ","model":{"providerId":"google","modelId":"gemini-2.5-pro"}},{"role":"İnceleyen","instructions":"  "}],"maxRounds":4,"stopWord":" TAMAM "}"""

    @Test
    fun teamRoutesRequireToken() = api {
        assertEquals(HttpStatusCode.Unauthorized, send("GET", "/api/team", auth = false).status)
        assertEquals(HttpStatusCode.Unauthorized, send("POST", "/api/team/start", "{}", auth = false).status)
        assertEquals(HttpStatusCode.Unauthorized, send("POST", "/api/team/stop", auth = false).status)
    }

    @Test
    fun emptyTeamIsIdle() = api {
        val r = send("GET", "/api/team")
        assertEquals(HttpStatusCode.OK, r.status)
        val s = status(r.bodyAsText())
        assertEquals(TeamRunState.IDLE, s.state)
        assertEquals(TeamConfig.DEFAULT_STOP_WORD, s.config.stopWord)
    }

    @Test
    fun putSavesTrimmedConfig() = api {
        val r = send("PUT", "/api/team", twoMembers)
        assertEquals(HttpStatusCode.OK, r.status)
        val s = status(r.bodyAsText())
        assertEquals(listOf("Kod yazan", "İnceleyen"), s.config.members.map { it.role })
        assertEquals(null, s.config.members[1].instructions)
        assertEquals("TAMAM", s.config.stopWord)
        assertEquals(4, store.config.maxRounds)
    }

    @Test
    fun invalidConfigIsRejected() = api {
        assertEquals(HttpStatusCode.BadRequest, send("PUT", "/api/team", """{"members":[{"role":"tek"}]}""").status)
        assertEquals(HttpStatusCode.BadRequest, send("PUT", "/api/team", """{"members":[{"role":"a"},{"role":" "}]}""").status)
        assertEquals(
            HttpStatusCode.BadRequest,
            send("PUT", "/api/team", """{"members":[{"role":"a"},{"role":"b"}],"maxRounds":0}""").status,
        )
        assertEquals(
            HttpStatusCode.BadRequest,
            send("PUT", "/api/team", """{"members":[{"role":"a"},{"role":"b"}],"stopWord":""}""").status,
        )
        assertEquals(
            HttpStatusCode.BadRequest,
            send("PUT", "/api/team", """{"members":[{"role":"a","model":{"providerId":"a/b","modelId":"x"}},{"role":"b"}]}""").status,
        )
        assertEquals(
            HttpStatusCode.BadRequest,
            send("PUT", "/api/team", """{"members":[{"role":"a"},{"role":"b"}],"directory":"goreli/yol"}""").status,
        )
        assertEquals(HttpStatusCode.BadRequest, send("PUT", "/api/team", "{bozuk").status)
    }

    @Test
    fun startStopFlow() = api {
        val started = send("POST", "/api/team/start", """{"prompt":"  Hesap makinesi yaz ","config":$twoMembers}""")
        assertEquals(HttpStatusCode.OK, started.status)
        val s = status(started.bodyAsText())
        assertEquals(TeamRunState.RUNNING, s.state)
        assertEquals(listOf("ses_1", "ses_2"), s.members.map { it.sessionId })
        assertTrue(gateway.prompted.single().second.text.endsWith("Görev:\nHesap makinesi yaz"))

        // Çalışırken ayar ve yeniden başlatma: 409.
        assertEquals(HttpStatusCode.Conflict, send("PUT", "/api/team", twoMembers).status)
        val again = send("POST", "/api/team/start", """{"prompt":"x"}""")
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertTrue(again.bodyAsText().contains("team_running"))

        val stopped = send("POST", "/api/team/stop")
        assertEquals(HttpStatusCode.OK, stopped.status)
        assertEquals(TeamRunState.STOPPED, status(stopped.bodyAsText()).state)
        assertEquals(listOf("ses_1"), gateway.aborted)
    }

    @Test
    fun startNeedsPromptAndMembers() = api {
        assertEquals(HttpStatusCode.BadRequest, send("POST", "/api/team/start", """{"prompt":"  "}""").status)
        // Kayıtlı ekip boş: 400.
        assertEquals(HttpStatusCode.BadRequest, send("POST", "/api/team/start", """{"prompt":"görev"}""").status)
    }
}
