package com.gencode.app.client.git

import com.gencode.app.client.git.data.GitLogic
import com.gencode.app.core.api.GitFile
import com.gencode.app.core.api.GitStatusResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitLogicTest {
    private fun st(vararg paths: String) = GitStatusResponse("/d", "main", files = paths.map { GitFile(it, " ", "M") })

    @Test fun firstLoadSelectsEverything() {
        assertEquals(setOf("a", "b"), GitLogic.keepSelection(null, emptySet(), st("a", "b")))
    }

    @Test fun refreshKeepsChoicesAndSelectsNewFiles() {
        val old = st("a", "b")
        assertEquals(setOf("a", "c"), GitLogic.keepSelection(old, setOf("a"), st("a", "b", "c")))
    }

    @Test fun commitPaths() {
        val files = listOf(GitFile("a", " ", "M"), GitFile("yeni", "R", " ", origPath = "eski"))
        assertNull(GitLogic.commitPaths(files, emptySet()))
        assertEquals(emptyList<String>(), GitLogic.commitPaths(files, setOf("a", "yeni")))
        assertEquals(listOf("yeni", "eski"), GitLogic.commitPaths(files, setOf("yeni")))
    }

    @Test fun badgesAndSummary() {
        assertEquals('?', GitLogic.badge(GitFile("x", "?", "?")))
        assertEquals('U', GitLogic.badge(GitFile("x", "U", "U")))
        assertEquals('A', GitLogic.badge(GitFile("x", "A", " ")))
        assertEquals("main ↑2 ↓1", GitLogic.trackingSummary(GitStatusResponse("/d", "main", "origin/main", 2, 1)))
    }
}
