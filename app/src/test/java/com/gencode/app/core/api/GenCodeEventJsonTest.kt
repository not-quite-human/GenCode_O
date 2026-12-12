package com.gencode.app.core.api

import com.gencode.app.server.proxy.SseFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenCodeEventJsonTest {

    private val json = GenCodeJson.instance

    @Test
    fun eventsCarryTypeDiscriminator() {
        val text = json.encodeToString(GenCodeEvent.serializer(), GenCodeEvent.TextDelta("ses_1", "msg_1", 0, "a"))
        assertTrue(text, text.contains("\"type\":\"message.text.delta\""))
        assertTrue(text, text.contains("\"sessionId\":\"ses_1\""))
    }

    @Test
    fun everyEventRoundTrips() {
        val events: List<GenCodeEvent> = listOf(
            GenCodeEvent.StreamReady(true),
            GenCodeEvent.OpenCodeStatus(false, "koptu", resync = true),
            GenCodeEvent.SessionCreated("ses_1", "başlık", "/root/p", null),
            GenCodeEvent.SessionState("ses_1", SessionRunState.RETRYING, "yeniden", 2, 123L),
            GenCodeEvent.ToolFinished("ses_1", "msg_1", "c1", "bash", success = false, error = "hata"),
            GenCodeEvent.PermissionAsked("per_1", "ses_1", "bash", listOf("rm -rf x"), "onay?"),
            GenCodeEvent.PermissionReplied("per_1", "ses_1", PermissionDecision.REJECT),
            GenCodeEvent.Error(null, null, "provider", "mesaj"),
            GenCodeEvent.Error("ses_1", "msg_1", "provider.quota", "kota", status = 429, retryAfterMs = 1_000),
            GenCodeEvent.SessionState("ses_1", SessionRunState.FAILED, "kota", errorKind = "provider.quota", errorStatus = 429),
            GenCodeEvent.ProviderSwitched(
                "ses_1", ModelEntry("google", "g"), ModelEntry("openrouter", "o"), "quota", "Gemini kotası doldu", 5L, resent = true,
            ),
            GenCodeEvent.ProvidersExhausted("ses_1", "hepsi dolu", 9L, "Gemini"),
        )
        for (e in events) {
            val text = json.encodeToString(GenCodeEvent.serializer(), e)
            assertEquals(text, e, json.decodeFromString(GenCodeEvent.serializer(), text))
        }
    }

    @Test
    fun nullFieldsAreOmitted() {
        val text = json.encodeToString(GenCodeEvent.serializer(), GenCodeEvent.SessionCreated("ses_1"))
        assertFalse(text, text.contains("null"))
    }

    @Test
    fun decisionsUseWireNames() {
        val req = json.decodeFromString(PermissionReplyRequest.serializer(), """{"decision":"always"}""")
        assertEquals(PermissionDecision.ALWAYS, req.decision)
    }

    @Test
    fun sseFrameHasIdEventAndSingleLineData() {
        val frame = SseFrames.event(7, GenCodeEvent.TextDelta("ses_1", "msg_1", 0, "satır1\nsatır2"))
        val lines = frame.trimEnd('\n').split("\n")
        assertEquals("id: 7", lines[0])
        assertEquals("event: message.text.delta", lines[1])
        assertTrue(lines[2].startsWith("data: {"))
        assertEquals("tek satır olmalı", 3, lines.size)
        assertTrue(frame.endsWith("\n\n"))
    }

    @Test
    fun streamReadyFrameHasNoIdWhenSeqIsZero() {
        val frame = SseFrames.event(0, GenCodeEvent.StreamReady(true))
        assertTrue(frame, frame.startsWith("event: stream.ready\n"))
    }
}
