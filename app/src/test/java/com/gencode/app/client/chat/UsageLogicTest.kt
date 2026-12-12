package com.gencode.app.client.chat

import com.gencode.app.client.chat.data.UsageLogic
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.SessionUsage
import com.gencode.app.core.api.TokenUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageLogicTest {

    @Test fun measuredUsageWinsOverEstimate() {
        val line = UsageLogic.line(SessionUsage("s", contextTokens = 50_000, contextLimit = 100_000, cost = 0.2), 999, 200_000)
        assertTrue(line.measured)
        assertEquals(50_000L, line.contextTokens)
        assertEquals(50, line.remainingPercent)
        assertEquals(0.2, line.cost!!, 0.0)
    }

    @Test fun estimateUsesFallbackWindow() {
        val line = UsageLogic.line(null, 20_000, 200_000)
        assertFalse(line.measured)
        assertEquals(90, line.remainingPercent)
    }

    @Test fun liveUsageEventsUpdateCostAndKeepContext() {
        val start = mapOf("s" to SessionUsage("s", contextTokens = 10, contextLimit = 100, cost = 0.1))
        val out = UsageLogic.reduce(start, listOf(GenCodeEvent.UsageUpdated("s", 0.5, TokenUsage(input = 7)), GenCodeEvent.UsageUpdated("t", 1.0)))
        assertEquals(0.5, out.getValue("s").cost!!, 0.0)
        assertEquals(10L, out.getValue("s").contextTokens)
        assertEquals(7L, out.getValue("s").tokens!!.input)
        assertEquals(1.0, out.getValue("t").cost!!, 0.0)
    }
}
