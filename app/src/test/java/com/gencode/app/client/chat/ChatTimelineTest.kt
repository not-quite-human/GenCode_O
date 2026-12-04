package com.gencode.app.client.chat

import com.gencode.app.client.chat.data.AssistantTextItem
import com.gencode.app.client.chat.data.ChatTimeline
import com.gencode.app.client.chat.data.PermissionItem
import com.gencode.app.client.chat.data.PermissionStatus
import com.gencode.app.client.chat.data.ToolItem
import com.gencode.app.client.chat.data.ToolStatus
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.SessionRunState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTimelineTest {
    private val s = "ses1"
    private val m = "msg1"

    @Test fun textDeltasAreConcatenatedIntoOneItem() {
        val out = ChatTimeline.reduce(
            emptyList(),
            listOf(
                GenCodeEvent.TextDelta(s, m, 0, "Mer"),
                GenCodeEvent.TextDelta(s, m, 0, "haba"),
            ),
        )
        val item = out.single() as AssistantTextItem
        assertEquals("Merhaba", item.text)
        assertTrue(item.streaming)
    }

    @Test fun textEndCorrectsMissedDeltasAndStopsStreaming() {
        val out = ChatTimeline.reduce(
            emptyList(),
            listOf(GenCodeEvent.TextDelta(s, m, 0, "Mer"), GenCodeEvent.TextEnd(s, m, 0, "Merhaba dünya")),
        )
        val item = out.single() as AssistantTextItem
        assertEquals("Merhaba dünya", item.text)
        assertFalse(item.streaming)
    }

    @Test fun differentPartsAreSeparateItems() {
        val out = ChatTimeline.reduce(
            emptyList(),
            listOf(GenCodeEvent.TextDelta(s, m, 0, "a"), GenCodeEvent.TextDelta(s, m, 1, "b")),
        )
        assertEquals(2, out.size)
    }

    @Test fun toolLifecycleUpdatesSameCard() {
        val input = JsonObject(mapOf("filePath" to JsonPrimitive("a.kt")))
        val out = ChatTimeline.reduce(
            emptyList(),
            listOf(
                GenCodeEvent.ToolStarted(s, m, "t1", "edit"),
                GenCodeEvent.ToolCalled(s, m, "t1", null, input),
                GenCodeEvent.ToolFinished(s, m, "t1", null, success = true, output = "ok"),
            ),
        )
        val tool = out.single() as ToolItem
        assertEquals("edit", tool.name)
        assertEquals(ToolStatus.SUCCESS, tool.status)
        assertEquals(input, tool.input)
        assertEquals("ok", tool.output)
    }

    @Test fun failedToolKeepsError() {
        val out = ChatTimeline.reduce(
            emptyList(),
            listOf(GenCodeEvent.ToolFinished(s, m, "t1", "bash", success = false, error = "exit 1")),
        )
        val tool = out.single() as ToolItem
        assertEquals(ToolStatus.FAILED, tool.status)
        assertEquals("exit 1", tool.error)
    }

    @Test fun permissionAskedThenReplied() {
        val asked = GenCodeEvent.PermissionAsked("p1", s, "edit", listOf("/a.kt"))
        val pending = ChatTimeline.reduce(emptyList(), listOf(asked)).single() as PermissionItem
        assertEquals(PermissionStatus.PENDING, pending.status)

        val done = ChatTimeline.reduce(listOf(pending), listOf(GenCodeEvent.PermissionReplied("p1", s, PermissionDecision.ALWAYS)))
            .single() as PermissionItem
        assertEquals(PermissionStatus.RESOLVED, done.status)
        assertEquals(PermissionDecision.ALWAYS, done.decision)
        assertEquals("edit", done.action)
    }

    @Test fun duplicateAskDoesNotResetResolvedPermission() {
        val asked = GenCodeEvent.PermissionAsked("p1", s, "edit", listOf("/a.kt"))
        val replied = GenCodeEvent.PermissionReplied("p1", s, PermissionDecision.ONCE)
        val out = ChatTimeline.reduce(emptyList(), listOf(asked, replied, asked))
        assertEquals(PermissionStatus.RESOLVED, (out.single() as PermissionItem).status)
    }

    @Test fun idleStateStopsStreamingAndInterruptsRunningTools() {
        val out = ChatTimeline.reduce(
            emptyList(),
            listOf(
                GenCodeEvent.TextDelta(s, m, 0, "x"),
                GenCodeEvent.ToolCalled(s, m, "t1", "bash"),
                GenCodeEvent.SessionState(s, SessionRunState.INTERRUPTED),
            ),
        )
        assertFalse((out[0] as AssistantTextItem).streaming)
        assertEquals(ToolStatus.INTERRUPTED, (out[1] as ToolItem).status)
    }

    @Test fun timelineIsCapped() {
        val events = (0 until ChatTimeline.MAX_ITEMS + 50).map { GenCodeEvent.TextEnd(s, "m$it", 0, "t$it") }
        val out = ChatTimeline.reduce(emptyList(), events)
        assertEquals(ChatTimeline.MAX_ITEMS, out.size)
        assertEquals("t${ChatTimeline.MAX_ITEMS + 49}", (out.last() as AssistantTextItem).text)
    }
}
