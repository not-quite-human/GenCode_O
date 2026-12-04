package com.gencode.app.server.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SseDataParserTest {

    private fun SseDataParser.feedAll(vararg lines: String): List<String> = lines.mapNotNull { feed(it) }

    @Test
    fun dataLineEndsWithBlankLine() {
        val p = SseDataParser()
        assertNull(p.feed("""data: {"a":1}"""))
        assertEquals("""{"a":1}""", p.feed(""))
    }

    @Test
    fun heartbeatCommentsAreIgnored() {
        val p = SseDataParser()
        assertEquals(emptyList<String>(), p.feedAll(": heartbeat", ""))
    }

    @Test
    fun multiLineDataIsJoinedWithNewline() {
        val p = SseDataParser()
        assertEquals(listOf("a\nb"), p.feedAll("data: a", "data: b", ""))
    }

    @Test
    fun noSpaceAfterColonIsAccepted() {
        val p = SseDataParser()
        assertEquals(listOf("x"), p.feedAll("data:x", ""))
    }

    @Test
    fun otherFieldsAreIgnoredAndEventsAreSeparated() {
        val p = SseDataParser()
        val out = p.feedAll("id: 1", "event: foo", "data: one", "", "retry: 10", "data: two", "")
        assertEquals(listOf("one", "two"), out)
    }

    @Test
    fun blankLineWithoutDataEmitsNothing() {
        val p = SseDataParser()
        assertEquals(emptyList<String>(), p.feedAll("", "", ""))
    }
}
