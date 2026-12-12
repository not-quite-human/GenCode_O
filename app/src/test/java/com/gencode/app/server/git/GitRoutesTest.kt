package com.gencode.app.server.git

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
import io.ktor.server.testing.testApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitRoutesTest {
    private fun fixed(exec: GitExec) = object : GitRunner {
        override suspend fun git(dir: String, args: List<String>, timeoutMs: Long) = exec
    }

    private fun deps(runner: GitRunner) = ApiDeps(
        token = "tok",
        version = "test",
        deviceName = "Test",
        startedAtMillis = 0,
        snapshot = { OpenCodeSnapshot(running = true, activeModel = null) },
        git = GitDeps(GitService(runner)),
    )

    @Test fun requiresToken() = testApplication {
        application { gencodeModule(deps(fixed(GitExec(0, "", "")))) }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/git/status?dir=/d").status)
    }

    @Test fun statusReturnsParsedJson() = testApplication {
        application { gencodeModule(deps(fixed(GitExec(0, "## main...origin/main [ahead 1]\u0000 M a.kt\u0000", "")))) }
        val r = client.get("/api/git/status?dir=/root/proje") { header(HttpHeaders.Authorization, "Bearer tok") }
        assertEquals(HttpStatusCode.OK, r.status)
        val body = r.bodyAsText()
        assertTrue(body, body.contains("\"branch\":\"main\""))
        assertTrue(body, body.contains("\"ahead\":1"))
        assertTrue(body, body.contains("\"path\":\"a.kt\""))
    }

    @Test fun errorsBecomeTurkishJson() = testApplication {
        application { gencodeModule(deps(fixed(GitExec(128, "", "fatal: not a git repository")))) }
        val r = client.post("/api/git/commit") {
            header(HttpHeaders.Authorization, "Bearer tok")
            contentType(ContentType.Application.Json)
            setBody("""{"dir":"/root/proje","message":"m"}""")
        }
        assertEquals(HttpStatusCode.NotFound, r.status)
        assertTrue(r.bodyAsText().contains("not_a_repo"))
    }
}
