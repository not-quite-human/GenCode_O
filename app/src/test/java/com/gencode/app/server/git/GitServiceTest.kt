package com.gencode.app.server.git

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Çağrıları kaydeden, argümanlara göre hazır yanıt veren sahte git. */
private class FakeGit(private val answer: (List<String>) -> GitExec = { GitExec(0, "", "") }) : GitRunner {
    val calls = mutableListOf<List<String>>()
    override suspend fun git(dir: String, args: List<String>, timeoutMs: Long): GitExec {
        calls += args
        return answer(args)
    }
}

class GitServiceTest {

    @Test fun parsesStatusWithUpstreamRenameAndUntracked() {
        val out = "## main...origin/main [ahead 2, behind 1]\u0000 M app/a.kt\u0000A  yeni.txt\u0000R  b2.kt\u0000b.kt\u0000?? not ekle.md\u0000"
        val st = GitService.parseStatus("/root/proje", out)
        assertEquals("main", st.branch)
        assertEquals("origin/main", st.upstream)
        assertEquals(2, st.ahead)
        assertEquals(1, st.behind)
        assertEquals(listOf("app/a.kt", "yeni.txt", "b2.kt", "not ekle.md"), st.files.map { it.path })
        assertEquals("b.kt", st.files[2].origPath)
        assertTrue(st.files[3].untracked)
        assertTrue(st.files[1].staged)
        assertFalse(st.files[0].staged)
    }

    @Test fun parsesStatusWithoutUpstreamAndFreshRepo() {
        assertNull(GitService.parseStatus("/d", "## ozellik\u0000").upstream)
        assertEquals("ozellik", GitService.parseStatus("/d", "## ozellik\u0000").branch)
        assertEquals("main", GitService.parseStatus("/d", "## No commits yet on main\u0000").branch)
        assertNull(GitService.parseStatus("/d", "## HEAD (no branch)\u0000").branch)
        assertNull(GitService.parseStatus("/d", "## main...origin/main [gone]\u0000").upstream)
    }

    @Test fun parsesBranchesSkippingRemoteHead() {
        val out = "*\trefs/heads/main\n \trefs/heads/ozellik\n \trefs/remotes/origin/HEAD\n \trefs/remotes/origin/main\n"
        val b = GitService.parseBranches(out)
        assertEquals(listOf("main", "ozellik", "origin/main"), b.map { it.name })
        assertTrue(b[0].current)
        assertTrue(b[2].remote)
    }

    @Test fun commitAllAddsEverythingThenCommits() = runBlocking {
        val git = FakeGit { GitExec(0, "[main abc123] mesaj", "") }
        val r = GitService(git).commit("/root/proje", "  mesaj  ", null)
        assertTrue(r.ok)
        assertEquals(listOf(listOf("add", "-A"), listOf("commit", "-m", "mesaj")), git.calls)
    }

    @Test fun commitSelectedPathsUsesDoubleDash() = runBlocking {
        val git = FakeGit()
        GitService(git).commit("/root/proje", "m", listOf("-rf", "a.kt"))
        assertEquals(listOf("add", "-A", "--", "-rf", "a.kt"), git.calls[0])
    }

    @Test fun commitErrorsAreExplained() = runBlocking {
        val nothing = FakeGit { if (it[0] == "commit") GitExec(1, "nothing to commit, working tree clean", "") else GitExec(0, "", "") }
        expect("nothing_to_commit") { GitService(nothing).commit("/d", "m", null) }
        val identity = FakeGit { if (it[0] == "commit") GitExec(128, "", "*** Please tell me who you are.") else GitExec(0, "", "") }
        expect("git_identity") { GitService(identity).commit("/d", "m", null) }
        expect("bad_request") { GitService(FakeGit()).commit("/d", "   ", null) }
    }

    @Test fun pushWithoutUpstreamSetsIt() = runBlocking {
        val git = FakeGit { if (it[0] == "status") GitExec(0, "## yeni\u0000", "") else GitExec(0, "", "ok") }
        GitService(git).push("/d")
        assertEquals(listOf("push", "-u", "origin", "HEAD"), git.calls.last())
    }

    @Test fun pushAuthAndRejectErrors() = runBlocking {
        fun svc(err: String) = GitService(
            FakeGit { if (it[0] == "status") GitExec(0, "## main...origin/main\u0000", "") else GitExec(128, "", err) },
        )
        expect("git_auth") { svc("fatal: could not read Username for 'https://github.com': terminal prompts disabled").push("/d") }
        expect("push_rejected") { svc("! [rejected] main -> main (fetch first)").push("/d") }
    }

    @Test fun pullIsFastForwardOnly() = runBlocking {
        val git = FakeGit()
        GitService(git).pull("/d")
        assertEquals(listOf("pull", "--ff-only"), git.calls.single())
        expect("diverged") {
            GitService(FakeGit { GitExec(128, "", "fatal: Not possible to fast-forward, aborting.") }).pull("/d")
        }
    }

    @Test fun checkoutValidatesBranchAndTracksRemote() = runBlocking {
        expect("bad_request") { GitService(FakeGit()).checkout("/d", "--force", false) }
        expect("bad_request") { GitService(FakeGit()).checkout("/d", "a..b", false) }
        val git = FakeGit { args -> if (args == listOf("switch", "origin/ozellik") || args == listOf("switch", "ozellik")) GitExec(1, "", "invalid reference") else GitExec(0, "", "") }
        GitService(git).checkout("/d", "origin/ozellik", false)
        assertEquals(listOf("switch", "-c", "ozellik", "--track", "origin/ozellik"), git.calls.last())
    }

    @Test fun relativeDirIsRejectedAndNotARepoIsExplained() = runBlocking {
        expect("bad_request") { GitService(FakeGit()).status("proje") }
        expect("not_a_repo") {
            GitService(FakeGit { GitExec(128, "", "fatal: not a git repository (or any of the parent directories): .git") }).status("/d")
        }
    }

    @Test fun termuxCommandQuotesEveryArgument() {
        val cmd = TermuxGitRunner.command("ubuntu", "/root/my proje", listOf("commit", "-m", "it's \$(rm -rf /)"))
        assertTrue(cmd.startsWith("proot-distro login ubuntu -- bash -c '"))
        // İçteki komut tek tırnakla korunur; $(...) çalıştırılmaz.
        assertTrue(cmd.contains("GIT_TERMINAL_PROMPT=0"))
        assertFalse(cmd.contains("-C /root/my proje"))
    }

    private suspend fun expect(code: String, block: suspend () -> Unit) {
        try {
            block()
            fail("$code bekleniyordu")
        } catch (e: GitException) {
            assertEquals(code, e.code)
        }
    }
}
