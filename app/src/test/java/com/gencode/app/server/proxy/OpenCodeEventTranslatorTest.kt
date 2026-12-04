package com.gencode.app.server.proxy

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.SessionRunState
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeEventTranslatorTest {

    private val t = OpenCodeEventTranslator()

    @Test
    fun textDeltaAndEnd() {
        assertEquals(
            listOf(GenCodeEvent.TextDelta("ses_1", "msg_1", 0, "Merhaba")),
            t.translate(Raw.TEXT_DELTA),
        )
        assertEquals(
            listOf(GenCodeEvent.TextEnd("ses_1", "msg_1", 0, "Merhaba dünya")),
            t.translate(Raw.TEXT_ENDED),
        )
    }

    @Test
    fun toolNameIsRememberedFromInputStarted() {
        assertEquals(listOf(GenCodeEvent.ToolStarted("ses_1", "msg_1", "call_1", "bash")), t.translate(Raw.TOOL_STARTED))

        val called = t.translate(Raw.TOOL_CALLED).single() as GenCodeEvent.ToolCalled
        assertEquals("bash", called.name)
        assertEquals(JsonPrimitive("ls"), called.input["command"])

        val done = t.translate(Raw.TOOL_SUCCESS).single() as GenCodeEvent.ToolFinished
        assertEquals("bash", done.name)
        assertTrue(done.success)
        assertEquals("a.txt\nb.txt", done.output)
    }

    @Test
    fun toolFailureCarriesErrorMessage() {
        val failed = t.translate(Raw.TOOL_FAILED).single() as GenCodeEvent.ToolFinished
        assertEquals(false, failed.success)
        assertEquals("izin yok", failed.error)
    }

    @Test
    fun longToolOutputIsTruncated() {
        val long = "x".repeat(GenCodeEvent.ToolFinished.MAX_OUTPUT_CHARS + 100)
        val raw = """{"type":"session.tool.success","data":{"sessionID":"s","assistantMessageID":"m","id":"c","content":[{"type":"text","text":"$long"}],"executed":true}}"""
        val done = t.translate(raw).single() as GenCodeEvent.ToolFinished
        assertTrue(done.outputTruncated)
        assertEquals(GenCodeEvent.ToolFinished.MAX_OUTPUT_CHARS, done.output!!.length)
    }

    @Test
    fun permissionAskedAndReplied() {
        val asked = t.translate(Raw.PERMISSION_ASKED).single() as GenCodeEvent.PermissionAsked
        assertEquals("per_1", asked.permissionId)
        assertEquals("ses_1", asked.sessionId)
        assertEquals("edit", asked.action)
        assertEquals(listOf("/root/a.txt"), asked.resources)

        assertEquals(
            listOf(GenCodeEvent.PermissionReplied("per_1", "ses_1", PermissionDecision.ONCE)),
            t.translate(Raw.PERMISSION_REPLIED),
        )
    }

    @Test
    fun executionLifecycle() {
        assertEquals(
            listOf(GenCodeEvent.SessionState("ses_1", SessionRunState.BUSY)),
            t.translate(Raw.EXEC_STARTED),
        )
        assertEquals(
            listOf(GenCodeEvent.SessionState("ses_1", SessionRunState.INTERRUPTED, message = "user")),
            t.translate(Raw.EXEC_INTERRUPTED),
        )
    }

    @Test
    fun executionFailureProducesStateAndError() {
        val out = t.translate(Raw.EXEC_FAILED)
        assertEquals(2, out.size)
        assertEquals(SessionRunState.FAILED, (out[0] as GenCodeEvent.SessionState).state)
        val err = out[1] as GenCodeEvent.Error
        assertEquals("provider", err.kind)
        assertEquals("API anahtarı geçersiz", err.message)
    }

    @Test
    fun unknownMalformedAndIncompleteEventsAreDropped() {
        assertEquals(emptyList<GenCodeEvent>(), t.translate(Raw.CONNECTED))
        assertEquals(emptyList<GenCodeEvent>(), t.translate("""{"type":"pty.created","data":{}}"""))
        assertEquals(emptyList<GenCodeEvent>(), t.translate("bu json değil"))
        assertEquals(emptyList<GenCodeEvent>(), t.translate("[1,2]"))
        // sessionID eksik
        assertEquals(emptyList<GenCodeEvent>(), t.translate("""{"type":"session.text.delta","data":{"delta":"x"}}"""))
    }
}
