package com.gencode.app.client.github

import com.gencode.app.client.github.data.GhBranchRef
import com.gencode.app.client.github.data.GhOwner
import com.gencode.app.client.github.data.GhPull
import com.gencode.app.client.github.data.GhWorkflowRun
import com.gencode.app.client.github.data.GitHubApi
import com.gencode.app.client.github.data.GitHubException
import com.gencode.app.client.github.data.GitHubLogic
import com.gencode.app.client.github.data.GitHubTask
import com.gencode.app.client.github.data.GitHubTaskStore
import com.gencode.app.client.github.data.GitHubTaskTracker
import com.gencode.app.client.github.data.RunState
import com.gencode.app.core.pairing.BlobStorage
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Talimat gönderme ve izleme: komut metni, çalışma/PR eşleştirme, API istekleri ve izleyici. */
class GitHubInstructionTest {

    // ---- yardımcılar ----

    private val t0 = "2026-12-12T09:00:00Z"
    private fun at(secondsAfter: Long) = Instant.parse(t0).plusSeconds(secondsAfter).toString()
    private val t0Millis = Instant.parse(t0).toEpochMilli()

    private fun run(id: Long, created: String, status: String = "queued", conclusion: String? = null) =
        GhWorkflowRun(id = id, status = status, conclusion = conclusion, htmlUrl = "https://github.com/me/app/actions/runs/$id", createdAt = created)

    private fun pull(
        number: Int,
        created: String,
        ref: String = "opencode/issue7-20261212",
        login: String = "opencode-agent[bot]",
        body: String? = null,
    ) = GhPull(
        id = number * 10L, number = number, title = "PR $number", htmlUrl = "https://github.com/me/app/pull/$number",
        state = "open", user = GhOwner(login), head = GhBranchRef(ref), body = body, createdAt = created,
    )

    private fun task(number: Int = 7, commentId: Long = 1, at: String = t0, isPr: Boolean = false) = GitHubTask(
        repo = "me/app", number = number, title = "Hata", isPullRequest = isPr, instruction = "düzelt",
        commentId = commentId, commentUrl = "https://github.com/me/app/issues/$number#issuecomment-$commentId", commentedAt = at,
    )

    private class Reply(val code: Int, val body: String)

    private val requests = mutableListOf<Request>()
    private val bodies = mutableListOf<String?>()

    private fun api(route: (Request) -> Reply): GitHubApi {
        val client = OkHttpClient.Builder().addInterceptor(
            Interceptor { chain ->
                val req = chain.request()
                requests += req
                bodies += req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }
                val r = route(req)
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(r.code).message("x")
                    .body(r.body.toResponseBody("application/json".toMediaType())).build()
            },
        ).build()
        return GitHubApi(client, baseUrl = "https://api.example.test")
    }

    // ---- komut metni ----

    @Test fun instructionCommentAddsCommandOnce() {
        assertEquals("/opencode bu hatayı düzelt", GitHubLogic.instructionComment("  bu hatayı düzelt \n"))
        assertEquals("/opencode testi ekle", GitHubLogic.instructionComment("/opencode testi ekle"))
        assertEquals("/opencode testi ekle", GitHubLogic.instructionComment("/oc testi ekle"))
        assertEquals("/opencode çok\nsatırlı", GitHubLogic.instructionComment("çok\nsatırlı"))
    }

    @Test fun emptyOrTooLongInstructionIsRejected() {
        assertNull(GitHubLogic.instructionComment("   "))
        assertNull(GitHubLogic.instructionComment("/opencode"))
        assertNull(GitHubLogic.instructionComment("x".repeat(GitHubLogic.MAX_COMMENT_LENGTH)))
    }

    // ---- durum ----

    @Test fun runStateMapsFourStates() {
        assertEquals(RunState.WAITING, GitHubLogic.runState(null))
        assertEquals(RunState.WAITING, GitHubLogic.runState(run(1, t0, "queued")))
        assertEquals(RunState.WAITING, GitHubLogic.runState(run(1, t0, "waiting")))
        assertEquals(RunState.RUNNING, GitHubLogic.runState(run(1, t0, "in_progress")))
        assertEquals(RunState.SUCCESS, GitHubLogic.runState(run(1, t0, "completed", "success")))
        assertEquals(RunState.FAILED, GitHubLogic.runState(run(1, t0, "completed", "failure")))
        assertEquals(RunState.FAILED, GitHubLogic.runState(run(1, t0, "completed", "cancelled")))
    }

    @Test fun matchRunPicksEarliestAfterCommentSkippingSkippedAndClaimed() {
        val runs = listOf(
            run(1, at(-600)), // yorumdan çok önce
            run(2, at(1), "completed", "skipped"), // komutsuz başka yorum
            run(3, at(3)),
            run(4, at(2)),
            run(5, at(30)),
        )
        assertEquals(4L, GitHubLogic.matchRun(runs, t0)!!.id)
        assertEquals(3L, GitHubLogic.matchRun(runs, t0, claimed = setOf(4L))!!.id)
        // Saat kayması: yorumdan birkaç saniye önce görünen çalışma da kabul edilir.
        assertEquals(9L, GitHubLogic.matchRun(listOf(run(9, at(-5))), t0)!!.id)
        assertNull(GitHubLogic.matchRun(listOf(run(1, at(-600))), t0))
    }

    @Test fun runSearchSinceSubtractsSkew() {
        assertEquals("2026-12-12T08:59:50Z", GitHubLogic.runSearchSince(t0))
        assertNull(GitHubLogic.runSearchSince("bozuk"))
    }

    @Test fun openCodePullDetection() {
        assertTrue(GitHubLogic.isOpenCodePull(pull(1, t0)))
        assertTrue(GitHubLogic.isOpenCodePull(pull(1, t0, ref = "feature", login = "opencode-agent[bot]")))
        assertTrue(GitHubLogic.isOpenCodePull(pull(1, t0, ref = "opencode/pr3", login = "me")))
        assertFalse(GitHubLogic.isOpenCodePull(pull(1, t0, ref = "claude/x", login = "me")))
    }

    @Test fun pullForTaskMatchesIssueByBranchOrBody() {
        val old = pull(10, at(-3600))
        val other = pull(11, at(60), ref = "opencode/issue70-1")
        val byBody = pull(12, at(90), ref = "opencode/abc", body = "Closes #7")
        val byBranch = pull(13, at(120))
        assertEquals(12, GitHubLogic.pullForTask(task(), listOf(old, other, byBranch, byBody))!!.number)
        assertEquals(13, GitHubLogic.pullForTask(task(), listOf(old, other, byBranch))!!.number)
        assertNull(GitHubLogic.pullForTask(task(), listOf(old, other)))
        // PR'a verilen talimatta sonuç PR'ın kendisidir; ayrıca aranmaz.
        assertNull(GitHubLogic.pullForTask(task(isPr = true), listOf(byBranch)))
    }

    @Test fun needsPollingUntilDoneOrTimeout() {
        assertTrue(GitHubLogic.needsPolling(task(), t0Millis + 60_000))
        assertFalse(GitHubLogic.needsPolling(task(), t0Millis + 61 * 60_000))
        assertFalse(GitHubLogic.needsPolling(task().copy(runState = RunState.FAILED), t0Millis + 60_000))
        // Başarılı ama PR henüz görünmedi: kısa bir süre daha bakılır.
        assertTrue(GitHubLogic.needsPolling(task().copy(runState = RunState.SUCCESS), t0Millis + 60_000))
        assertFalse(GitHubLogic.needsPolling(task().copy(runState = RunState.SUCCESS, prUrl = "u", prNumber = 1), t0Millis + 60_000))
        assertFalse(GitHubLogic.needsPolling(task(isPr = true).copy(runState = RunState.SUCCESS), t0Millis + 60_000))
    }

    @Test fun updateTaskKeepsKnownRunAndRecordsFailure() {
        val first = GitHubLogic.updateTask(task(), listOf(run(5, at(2), "in_progress")), emptyList(), emptySet())
        assertEquals(5L, first.runId)
        assertEquals(RunState.RUNNING, first.runState)
        // Daha erken ama sonradan görünen bir çalışma bilinen eşleşmeyi değiştirmez.
        val second = GitHubLogic.updateTask(first, listOf(run(4, at(1)), run(5, at(2), "completed", "failure")), emptyList(), emptySet())
        assertEquals(5L, second.runId)
        assertEquals(RunState.FAILED, second.runState)
        assertEquals("failure", second.runConclusion)
    }

    // ---- API ----

    @Test fun openItemsListsIssuesAndPulls() = runBlocking {
        val gh = api {
            Reply(
                200,
                """[{"id":1,"number":7,"title":"Hata","html_url":"https://github.com/me/app/issues/7","state":"open","user":{"login":"me"}},
                   {"id":2,"number":8,"title":"PR","html_url":"https://github.com/me/app/pull/8","pull_request":{"html_url":"https://github.com/me/app/pull/8"}}]""",
            )
        }
        val items = gh.openItems("t", "me", "app")
        assertEquals(listOf(7, 8), items.map { it.number })
        assertFalse(items[0].isPullRequest)
        assertTrue(items[1].isPullRequest)
        val req = requests.single()
        assertEquals("/repos/me/app/issues", req.url.encodedPath)
        assertEquals("open", req.url.queryParameter("state"))
    }

    @Test fun postCommentSendsJsonBody() = runBlocking {
        val gh = api {
            Reply(201, """{"id":99,"html_url":"https://github.com/me/app/issues/7#issuecomment-99","created_at":"$t0","body":"/opencode düzelt"}""")
        }
        val c = gh.postComment("github_pat_X", "me", "app", 7, "/opencode düzelt \"tırnak\"")
        assertEquals(99L, c.id)
        assertEquals(t0, c.createdAt)
        val req = requests.single()
        assertEquals("POST", req.method)
        assertEquals("/repos/me/app/issues/7/comments", req.url.encodedPath)
        assertEquals("Bearer github_pat_X", req.header("Authorization"))
        val sent = Json.parseToJsonElement(bodies.single()!!).jsonObject["body"]!!.jsonPrimitive.content
        assertEquals("/opencode düzelt \"tırnak\"", sent)
    }

    @Test fun postCommentWithoutPermissionIsReadable() = runBlocking {
        try {
            api { Reply(403, """{"message":"Resource not accessible by personal access token"}""") }
                .postComment("t", "me", "app", 7, "/opencode x")
            fail("hata bekleniyordu")
        } catch (e: GitHubException) {
            assertEquals(403, e.status)
            assertTrue(e.userMessage.contains("izni"))
        }
    }

    @Test fun workflowRunsFiltersByEventAndCreated() = runBlocking {
        val gh = api {
            Reply(200, """{"total_count":1,"workflow_runs":[{"id":5,"status":"in_progress","conclusion":null,"html_url":"https://github.com/me/app/actions/runs/5","created_at":"$t0","event":"issue_comment"}]}""")
        }
        val runs = gh.workflowRuns("t", "me", "app", 42, "2026-12-12T08:59:50Z")
        assertEquals(5L, runs.single().id)
        val req = requests.single()
        assertEquals("/repos/me/app/actions/workflows/42/runs", req.url.encodedPath)
        assertEquals("issue_comment", req.url.queryParameter("event"))
        assertEquals(">=2026-12-12T08:59:50Z", req.url.queryParameter("created"))
    }

    @Test fun openCodePullsKeepsOnlyOpenCode() = runBlocking {
        val gh = api {
            Reply(
                200,
                """[{"id":1,"number":3,"title":"a","html_url":"u3","state":"open","user":{"login":"opencode-agent[bot]"},"head":{"ref":"opencode/issue7-1"},"created_at":"$t0"},
                   {"id":2,"number":4,"title":"b","html_url":"u4","state":"closed","user":{"login":"me"},"head":{"ref":"claude/x"},"created_at":"$t0","merged_at":"$t0"}]""",
            )
        }
        assertEquals(listOf(3), gh.openCodePulls("t", "me", "app").map { it.number })
        assertEquals("all", requests.single().url.queryParameter("state"))
    }

    // ---- izleyici ----

    @Test fun trackerSkipsNetworkWhenNothingPending() = runBlocking {
        val gh = api { fail("istek beklenmiyordu"); Reply(500, "") }
        val done = task().copy(runState = RunState.FAILED)
        val result = GitHubTaskTracker(gh).refresh("t", "me", "app", 42, listOf(done), t0Millis + 60_000)
        assertEquals(listOf(done), result.tasks)
        assertNull(result.pulls)
        assertTrue(requests.isEmpty())
    }

    @Test fun trackerAssignsRunsOldestFirstAndFindsPull() = runBlocking {
        val gh = api { req ->
            when {
                req.url.encodedPath.endsWith("/runs") -> Reply(
                    200,
                    """{"workflow_runs":[
                        {"id":21,"status":"completed","conclusion":"success","html_url":"r21","created_at":"${at(2)}"},
                        {"id":22,"status":"in_progress","html_url":"r22","created_at":"${at(62)}"}]}""",
                )
                else -> Reply(
                    200,
                    """[{"id":1,"number":30,"title":"fix","html_url":"https://github.com/me/app/pull/30","state":"open","user":{"login":"opencode-agent[bot]"},"head":{"ref":"opencode/issue7-1"},"created_at":"${at(50)}"}]""",
                )
            }
        }
        val older = task(number = 7, commentId = 1, at = t0)
        val newer = task(number = 8, commentId = 2, at = at(60))
        val result = GitHubTaskTracker(gh).refresh("t", "me", "app", 42, listOf(newer, older), t0Millis + 120_000)
        val byId = result.tasks.associateBy { it.commentId }
        assertEquals(21L, byId[1]!!.runId)
        assertEquals(RunState.SUCCESS, byId[1]!!.runState)
        assertEquals(30, byId[1]!!.prNumber)
        assertEquals(22L, byId[2]!!.runId)
        assertEquals(RunState.RUNNING, byId[2]!!.runState)
        assertNull(byId[2]!!.prUrl)
        // Sıra korunur; çalışmalar en eski görevin zamanına göre aranır.
        assertEquals(listOf(2L, 1L), result.tasks.map { it.commentId })
        assertEquals(">=2026-12-12T08:59:50Z", requests.first { it.url.encodedPath.endsWith("/runs") }.url.queryParameter("created"))
        assertEquals(1, result.pulls!!.size)
    }

    // ---- depo ----

    private class MemoryBlob : BlobStorage {
        var value: String? = null
        override fun read() = value
        override fun write(value: String) { this.value = value }
    }

    @Test fun taskStoreRoundTripsAndCaps() {
        val blob = MemoryBlob()
        val store = GitHubTaskStore(blob)
        val tasks = (1..40).map { task(commentId = it.toLong()).copy(runState = RunState.RUNNING, runId = it.toLong()) }
        store.write(tasks)
        val read = GitHubTaskStore(blob).read()
        assertEquals(GitHubLogic.MAX_TASKS, read.size)
        assertEquals(tasks.first(), read.first())
        store.clear()
        assertTrue(store.read().isEmpty())
        blob.value = "{bozuk"
        assertTrue(store.read().isEmpty())
    }
}
