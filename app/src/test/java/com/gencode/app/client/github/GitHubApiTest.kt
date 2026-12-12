package com.gencode.app.client.github

import com.gencode.app.client.github.data.GitHubApi
import com.gencode.app.client.github.data.GitHubException
import com.gencode.app.client.github.data.WorkflowStatus
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Ağa çıkmadan: OkHttp interceptor'ı sahte GitHub yanıtları döndürür ve gelen istekleri kaydeder. */
class GitHubApiTest {

    private class Reply(val code: Int, val body: String, val headers: Map<String, String> = emptyMap())

    private val requests = mutableListOf<Request>()

    private fun api(route: (Request) -> Reply): GitHubApi {
        val client = OkHttpClient.Builder().addInterceptor(
            Interceptor { chain ->
                val req = chain.request()
                requests += req
                val r = route(req)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(r.code)
                    .message("x")
                    .apply { r.headers.forEach { (k, v) -> header(k, v) } }
                    .body(r.body.toResponseBody("application/json".toMediaType()))
                    .build()
            },
        ).build()
        return GitHubApi(client, baseUrl = "https://api.example.test")
    }

    @Test fun accountSendsTokenAndReadsExpiry() = runBlocking {
        val gh = api { Reply(200, """{"login":"octo","name":"Octo","extra":1}""", mapOf("github-authorization-token-expiration" to "2027-01-01 00:00:00 UTC")) }
        val acc = gh.account("github_pat_SECRET")
        assertEquals("octo", acc.user.login)
        assertEquals(1_798_761_600_000L, acc.expiresAtMillis)
        val req = requests.single()
        assertEquals("/user", req.url.encodedPath)
        assertEquals("Bearer github_pat_SECRET", req.header("Authorization"))
        assertEquals("application/vnd.github+json", req.header("Accept"))
        assertEquals(GitHubApi.API_VERSION, req.header("X-GitHub-Api-Version"))
    }

    @Test fun accountWithoutExpiryHeader() = runBlocking {
        assertNull(api { Reply(200, """{"login":"octo"}""") }.account("t").expiresAtMillis)
    }

    @Test fun badTokenGives401Message() = runBlocking {
        try {
            api { Reply(401, """{"message":"Bad credentials"}""") }.account("t")
            fail("hata bekleniyordu")
        } catch (e: GitHubException) {
            assertEquals(401, e.status)
            assertTrue(e.userMessage.contains("reddetti"))
        }
    }

    @Test fun networkErrorIsStatusZero() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { throw IOException("yok") }).build()
        try {
            GitHubApi(client, baseUrl = "https://api.example.test").account("t")
            fail("hata bekleniyordu")
        } catch (e: GitHubException) {
            assertEquals(0, e.status)
        }
    }

    @Test fun reposFollowsPaginationAndSorts() = runBlocking {
        val gh = api { req ->
            when (req.url.queryParameter("page")) {
                null -> Reply(
                    200,
                    """[{"id":1,"name":"a","full_name":"me/a","owner":{"login":"me"},"private":true,"html_url":"https://github.com/me/a","pushed_at":"2026-01-01T00:00:00Z"}]""",
                    mapOf("Link" to "<https://api.example.test/user/repos?per_page=100&page=2>; rel=\"next\""),
                )
                else -> Reply(
                    200,
                    """[{"id":2,"name":"b","full_name":"me/b","owner":{"login":"me"},"html_url":"https://github.com/me/b","pushed_at":"2026-06-01T00:00:00Z"}]""",
                )
            }
        }
        val repos = gh.repos("t")
        assertEquals(listOf("me/b", "me/a"), repos.map { it.fullName })
        assertTrue(repos.last().isPrivate)
        assertEquals(2, requests.size)
        assertEquals("100", requests.first().url.queryParameter("per_page"))
    }

    @Test fun reposStopsAtMaxPages() = runBlocking {
        val gh = api {
            Reply(200, "[]", mapOf("Link" to "<https://api.example.test/user/repos?page=9>; rel=\"next\""))
        }
        gh.repos("t", maxPages = 3)
        assertEquals(3, requests.size)
    }

    @Test fun workflowFoundMissingAndNoPermission() = runBlocking {
        val found = api {
            assertEquals("/repos/me/app/actions/workflows", it.url.encodedPath)
            Reply(200, """{"total_count":2,"workflows":[{"id":1,"name":"CI","path":".github/workflows/android.yml","state":"active"},{"id":2,"name":"opencode","path":".github/workflows/opencode.yml","state":"active","html_url":"https://github.com/me/app/actions/workflows/opencode.yml"}]}""")
        }.openCodeWorkflowStatus("t", "me", "app")
        assertTrue(found is WorkflowStatus.Found)
        assertTrue((found as WorkflowStatus.Found).active)

        val missing = api { Reply(200, """{"total_count":0,"workflows":[]}""") }.openCodeWorkflowStatus("t", "me", "app")
        assertEquals(WorkflowStatus.Missing, missing)

        val denied = api {
            Reply(403, """{"message":"Resource not accessible by personal access token"}""", mapOf("x-ratelimit-remaining" to "4999"))
        }.openCodeWorkflowStatus("t", "me", "app")
        assertEquals(WorkflowStatus.NoActionsPermission, denied)
    }

    @Test fun rateLimitIsNotReportedAsMissingPermission() = runBlocking {
        val st = api { Reply(403, """{"message":"API rate limit exceeded"}""", mapOf("x-ratelimit-remaining" to "0")) }
            .openCodeWorkflowStatus("t", "me", "app")
        assertTrue(st is WorkflowStatus.Failed)
        assertFalse(st == WorkflowStatus.NoActionsPermission)
    }

    @Test fun malformedJsonIsReadableError() = runBlocking {
        try {
            api { Reply(200, "<html>") }.account("t")
            fail("hata bekleniyordu")
        } catch (e: GitHubException) {
            assertTrue(e.userMessage.contains("okunamadı"))
        }
    }
}
