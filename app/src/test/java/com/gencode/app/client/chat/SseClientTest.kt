package com.gencode.app.client.chat

import com.gencode.app.client.chat.data.Backoff
import com.gencode.app.client.chat.data.GenCodeSseClient
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SseClientTest {

    @Test fun backoffGrowsAndIsCapped() {
        val b = Backoff(baseMillis = 1_000, maxMillis = 30_000, jitter = 0.0)
        assertEquals(1_000, b.delayMillis(1))
        assertEquals(2_000, b.delayMillis(2))
        assertEquals(4_000, b.delayMillis(3))
        assertEquals(30_000, b.delayMillis(10))
        assertEquals(30_000, b.delayMillis(100))
    }

    @Test fun backoffJitterStaysWithinBounds() {
        val low = Backoff(jitter = 0.2, random = { 0.0 }).delayMillis(3)   // 4000 * (1 - 0.2)
        val high = Backoff(jitter = 0.2, random = { 1.0 }).delayMillis(3)  // 4000 * (1 + 0.2)
        assertEquals(3_200, low)
        assertEquals(4_800, high)
    }

    @Test fun parsesServerFrameData() {
        // Sunucunun SseFrames.event çıktısındaki `data:` satırının aynısı.
        val original = GenCodeEvent.TextDelta("s1", "m1", 0, "selam")
        val data = GenCodeJson.instance.encodeToString(GenCodeEvent.serializer(), original)
        assertEquals(original, GenCodeSseClient.parse(data))
    }

    @Test fun unknownOrBrokenEventsAreDropped() {
        assertNull(GenCodeSseClient.parse("""{"type":"future.event","x":1}"""))
        assertNull(GenCodeSseClient.parse("not json"))
        assertTrue(GenCodeSseClient.parse("""{"type":"stream.ready","openCodeConnected":true}""") is GenCodeEvent.StreamReady)
    }
}
