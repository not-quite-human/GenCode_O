package com.gencode.app.client.chat

import com.gencode.app.client.chat.data.DiffLineType.ADDED
import com.gencode.app.client.chat.data.DiffLineType.CONTEXT
import com.gencode.app.client.chat.data.DiffLineType.HUNK
import com.gencode.app.client.chat.data.DiffLineType.REMOVED
import com.gencode.app.client.chat.data.Diffs
import com.gencode.app.client.chat.data.ToolKind
import com.gencode.app.client.chat.data.ToolPresentation
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffsTest {

    @Test fun singleLineChange() {
        val d = Diffs.fromStrings("a\nb\nc", "a\nB\nc")
        assertEquals(listOf(CONTEXT, REMOVED, ADDED, CONTEXT), d.map { it.type })
        assertEquals("b", d[1].text)
        assertEquals("B", d[2].text)
        assertEquals(2, d[1].oldNo)
        assertEquals(2, d[2].newNo)
    }

    @Test fun pureInsertionAndDeletion() {
        assertEquals(listOf(CONTEXT, ADDED), Diffs.fromStrings("a", "a\nb").map { it.type })
        assertEquals(listOf(CONTEXT, REMOVED), Diffs.fromStrings("a\nb", "a").map { it.type })
    }

    @Test fun identicalTextHasNoChanges() {
        val (added, removed) = Diffs.counts(Diffs.fromStrings("x\ny", "x\ny"))
        assertEquals(0, added); assertEquals(0, removed)
    }

    @Test fun longUnchangedRunsAreCollapsedToContext() {
        val body = (1..20).joinToString("\n") { "line$it" }
        val d = Diffs.fromStrings(body, body.replace("line10", "LINE10"))
        // 1 HUNK + 3 öncesi + 1 sil + 1 ekle + 3 sonrası
        assertEquals(1, d.count { it.type == HUNK })
        assertEquals(9, d.size)
    }

    @Test fun newContentIsAllAdded() {
        val d = Diffs.forNewContent("a\nb\n")
        assertEquals(listOf(ADDED, ADDED), d.map { it.type })
        assertEquals(listOf(1, 2), d.map { it.newNo })
    }

    @Test fun parsesUnifiedDiffWithLineNumbers() {
        val text = "--- a/x.kt\n+++ b/x.kt\n@@ -3,2 +3,2 @@\n ctx\n-old\n+new\n"
        val d = Diffs.parseUnified(text)
        assertTrue(Diffs.looksLikeUnified(text))
        assertEquals(listOf(REMOVED, ADDED), d.filter { it.type == REMOVED || it.type == ADDED }.map { it.type })
        val removed = d.first { it.type == REMOVED }
        val added = d.first { it.type == ADDED }
        assertEquals(4, removed.oldNo)
        assertEquals(4, added.newNo)
    }

    @Test fun editToolBuildsDiffFromOldAndNewString() {
        val input = JsonObject(
            mapOf(
                "filePath" to JsonPrimitive("/p/A.kt"),
                "oldString" to JsonPrimitive("val a = 1"),
                "newString" to JsonPrimitive("val a = 2"),
            ),
        )
        val v = ToolPresentation.from("edit", input, null)
        assertEquals(ToolKind.EDIT, v.kind)
        assertEquals("/p/A.kt", v.summary)
        assertEquals(1, Diffs.counts(v.diff!!).first)
        assertEquals(1, Diffs.counts(v.diff!!).second)
    }

    @Test fun writeToolShowsAllLinesAdded() {
        val v = ToolPresentation.from("write", JsonObject(mapOf("filePath" to JsonPrimitive("b.txt"), "content" to JsonPrimitive("1\n2"))), null)
        assertEquals(2, Diffs.counts(v.diff!!).first)
    }

    @Test fun shellToolExposesCommandAndNoDiff() {
        val v = ToolPresentation.from("bash", JsonObject(mapOf("command" to JsonPrimitive("ls -la"))), "out")
        assertEquals(ToolKind.SHELL, v.kind)
        assertEquals("ls -la", v.command)
        assertNull(v.diff)
        assertNotNull(v.summary)
    }
}
