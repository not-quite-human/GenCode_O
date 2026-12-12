package com.gencode.app.client.github

import com.gencode.app.client.github.data.GhOwner
import com.gencode.app.client.github.data.GhRepo
import com.gencode.app.client.github.data.GhWorkflow
import com.gencode.app.client.github.data.GitHubLogic
import com.gencode.app.client.github.data.WorkflowStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubLogicTest {

    private fun wf(path: String, state: String = "active") = GhWorkflow(id = path.hashCode().toLong(), name = path, path = path, state = state)

    @Test fun cleanTokenRemovesWhitespaceAndNewlines() {
        assertEquals("github_pat_ABC", GitHubLogic.cleanToken("  github_pat_A\nBC \n"))
    }

    @Test fun tokenKind() {
        assertEquals(GitHubLogic.TokenKind.FINE_GRAINED, GitHubLogic.tokenKind("github_pat_x"))
        assertEquals(GitHubLogic.TokenKind.CLASSIC, GitHubLogic.tokenKind("ghp_x"))
        assertEquals(GitHubLogic.TokenKind.UNKNOWN, GitHubLogic.tokenKind("abc"))
    }

    @Test fun findsOpenCodeWorkflowByPath() {
        val list = listOf(wf(".github/workflows/android.yml"), wf(".github/workflows/opencode.yml"))
        assertEquals(".github/workflows/opencode.yml", GitHubLogic.findOpenCodeWorkflow(list)!!.path)
    }

    @Test fun acceptsYamlExtension() {
        assertEquals(".github/workflows/opencode.yaml", GitHubLogic.findOpenCodeWorkflow(listOf(wf(".github/workflows/opencode.yaml")))!!.path)
    }

    @Test fun otherWorkflowsAreNotOpenCode() {
        assertNull(GitHubLogic.findOpenCodeWorkflow(listOf(wf(".github/workflows/android.yml"), wf(".github/workflows/my-opencode.yml"))))
        assertEquals(WorkflowStatus.Missing, GitHubLogic.workflowStatus(emptyList()))
    }

    @Test fun disabledWorkflowIsFoundButInactive() {
        val st = GitHubLogic.workflowStatus(listOf(wf(".github/workflows/opencode.yml", state = "disabled_manually")))
        assertTrue(st is WorkflowStatus.Found)
        assertEquals(false, (st as WorkflowStatus.Found).active)
    }

    @Test fun nextPageFromLinkHeader() {
        val link = "<https://api.github.com/user/repos?per_page=100&page=2>; rel=\"next\", " +
            "<https://api.github.com/user/repos?per_page=100&page=5>; rel=\"last\""
        assertEquals("https://api.github.com/user/repos?per_page=100&page=2", GitHubLogic.nextPageUrl(link))
        assertNull(GitHubLogic.nextPageUrl("<https://api.github.com/user/repos?page=1>; rel=\"prev\""))
        assertNull(GitHubLogic.nextPageUrl(null))
    }

    @Test fun parsesExpiryHeader() {
        assertEquals(1_798_761_600_000L, GitHubLogic.parseExpiry("2027-01-01 00:00:00 UTC"))
        assertNull(GitHubLogic.parseExpiry(null))
        assertNull(GitHubLogic.parseExpiry("yarın"))
    }

    @Test fun daysLeftRoundsDown() {
        val day = 86_400_000L
        assertEquals(2L, GitHubLogic.daysLeft(10 * day, 7 * day + 1))
        assertEquals(-1L, GitHubLogic.daysLeft(10 * day, 10 * day + 1))
    }

    @Test fun reposSortedByLastPushAndDeduplicated() {
        fun repo(id: Long, name: String, pushed: String?) =
            GhRepo(id = id, name = name, fullName = "me/$name", owner = GhOwner("me"), htmlUrl = "https://github.com/me/$name", pushedAt = pushed)
        val sorted = GitHubLogic.sortRepos(
            listOf(repo(1, "old", "2026-01-01T00:00:00Z"), repo(2, "new", "2026-12-01T00:00:00Z"), repo(1, "old", "2026-01-01T00:00:00Z"), repo(3, "never", null)),
        )
        assertEquals(listOf("new", "old", "never"), sorted.map { it.name })
    }

    @Test fun errorMessages() {
        assertTrue(GitHubLogic.errorMessage(401, null, null, forRepo = false).contains("reddetti"))
        assertTrue(GitHubLogic.errorMessage(403, null, "0", forRepo = true).contains("sınır"))
        assertTrue(GitHubLogic.errorMessage(403, null, "4999", forRepo = true).contains("izni yok"))
        assertTrue(GitHubLogic.errorMessage(404, null, null, forRepo = true).contains("bulunamadı"))
    }
}
