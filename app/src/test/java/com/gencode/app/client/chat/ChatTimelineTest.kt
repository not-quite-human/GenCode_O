package com.gencode.app.client.chat

import com.gencode.app.client.chat.data.AssistantTextItem
import com.gencode.app.client.chat.data.ChatTimeline
import com.gencode.app.client.chat.data.PermissionItem
import com.gencode.app.client.chat.data.PermissionStatus
import com.gencode.app.client.chat.data.ToolItem
import com.gencode.app.client.chat.data.ToolStatus
import com.gencode.app.client.chat.data.SendState
import com.gencode.app.client.chat.data.UserItem
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.HistoryEntry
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

    @Test fun providerSwitchBecomesThinNoticeOnce() {
        val from = com.gencode.app.core.api.ModelEntry("google", "gemini-2.5-flash")
        val to = com.gencode.app.core.api.ModelEntry("openrouter", "x:free")
        val e = GenCodeEvent.ProviderSwitched(s, from, to, "quota", "Gemini kotası doldu, OpenRouter'a geçildi", 5L, resent = true)
        val out = ChatTimeline.reduce(emptyList(), listOf(e, e))
        val notice = out.single() as com.gencode.app.client.chat.data.NoticeItem
        assertEquals("Gemini kotası doldu, OpenRouter'a geçildi", notice.text)
        assertEquals(com.gencode.app.client.chat.data.NoticeKind.PROVIDER_SWITCHED, notice.kind)

        val all = ChatTimeline.reduce(out, listOf(GenCodeEvent.ProvidersExhausted(s, "Tüm sağlayıcılar dolu", 9L)))
        assertEquals(com.gencode.app.client.chat.data.NoticeKind.PROVIDERS_EXHAUSTED, (all.last() as com.gencode.app.client.chat.data.NoticeItem).kind)
    }

    // ---- geçmiş ----------------------------------------------------------------------------------

    private val history = listOf(
        HistoryEntry.User("u1", "merhaba"),
        HistoryEntry.Event(GenCodeEvent.TextEnd(s, m, 0, "Selam")),
        HistoryEntry.Event(GenCodeEvent.ToolCalled(s, m, "t1", "bash")),
    )

    @Test fun historyBuildsItemsAndClosesUnfinishedToolsWhenIdle() {
        val out = ChatTimeline.fromHistory(history)
        assertEquals(listOf("u:u1", "t:$m:0", "tool:t1"), out.map { it.key })
        assertEquals(SendState.SENT, (out[0] as UserItem).sendState)
        assertEquals(ToolStatus.INTERRUPTED, (out[2] as ToolItem).status)

        val running = ChatTimeline.fromHistory(history, running = true)
        assertEquals(ToolStatus.RUNNING, (running[2] as ToolItem).status)
    }

    @Test fun mergeKeepsHistoryOrderAndAppendsLiveOnlyItems() {
        val hist = ChatTimeline.fromHistory(history, running = true)
        val live = ChatTimeline.reduce(
            emptyList(),
            listOf(
                GenCodeEvent.ToolFinished(s, m, "t1", "bash", success = true, output = "ok"),
                GenCodeEvent.TextDelta(s, "msg2", 0, "Yeni"),
            ),
        ) + UserItem("u:local", "merhaba", SendState.SENT) + UserItem("u:fail", "gitmedi", SendState.FAILED)

        val out = ChatTimeline.mergeHistory(hist, live)
        assertEquals(listOf("u:u1", "t:$m:0", "tool:t1", "t:msg2:0", "u:fail"), out.map { it.key })
        // Canlıdaki bitmiş araç geçmişteki "çalışıyor"dan önceliklidir.
        assertEquals(ToolStatus.SUCCESS, (out[2] as ToolItem).status)
    }

    @Test fun mergePrefersFinishedHistoryToolOverStaleLiveOne() {
        val hist = ChatTimeline.fromHistory(
            listOf(
                HistoryEntry.Event(GenCodeEvent.ToolCalled(s, m, "t1", "bash")),
                HistoryEntry.Event(GenCodeEvent.ToolFinished(s, m, "t1", "bash", success = true)),
            ),
        )
        val live = ChatTimeline.reduce(emptyList(), listOf(GenCodeEvent.ToolCalled(s, m, "t1", "bash")))
        assertEquals(ToolStatus.SUCCESS, (ChatTimeline.mergeHistory(hist, live).single() as ToolItem).status)
    }
}
