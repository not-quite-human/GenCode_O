package com.gencode.app.client.chat

import com.gencode.app.client.chat.data.ChatAlert
import com.gencode.app.client.chat.data.ChatAlertDetector
import com.gencode.app.core.api.FormField
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.SessionRunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAlertsTest {
    private val parents = mapOf("child" to "root")
    private val d = ChatAlertDetector(minTaskMillis = 30_000)

    private fun run(now: Long, vararg e: GenCodeEvent) =
        d.onEvents(e.toList(), now, isChild = { parents[it] != null }, rootOf = { parents[it] ?: it })

    private fun state(id: String, s: SessionRunState, msg: String? = null) = GenCodeEvent.SessionState(id, s, msg)

    @Test fun longTaskNotifiesWhenIdle() {
        assertTrue(run(0, state("root", SessionRunState.BUSY)).isEmpty())
        val out = run(45_000, state("root", SessionRunState.IDLE))
        assertEquals(listOf(ChatAlert.TaskFinished("root", 45_000, failed = false)), out)
    }

    @Test fun shortTaskAndUserStopAreSilentButFailureIsNot() {
        run(0, state("root", SessionRunState.BUSY))
        assertTrue(run(5_000, state("root", SessionRunState.IDLE)).isEmpty())

        run(10_000, state("root", SessionRunState.BUSY))
        assertTrue(run(90_000, state("root", SessionRunState.INTERRUPTED)).isEmpty())

        run(100_000, state("root", SessionRunState.BUSY))
        val failed = run(101_000, state("root", SessionRunState.FAILED, "kota")).single() as ChatAlert.TaskFinished
        assertTrue(failed.failed)
        assertEquals("kota", failed.message)
    }

    @Test fun idleWithoutKnownStartIsSilentAndChildrenAreIgnored() {
        assertTrue(run(50_000, state("root", SessionRunState.IDLE)).isEmpty())
        run(0, state("child", SessionRunState.BUSY))
        assertTrue(run(60_000, state("child", SessionRunState.IDLE)).isEmpty())
    }

    @Test fun questionFromSubagentIsReportedOnceForRootSession() {
        val ask = GenCodeEvent.FormAsked(
            "frm_1", "child", "Questions",
            listOf(FormField(key = "q", type = "string", title = "Hangi dosya?")),
        )
        assertEquals(listOf(ChatAlert.Question("root", "frm_1", "Hangi dosya?")), run(0, ask))
        assertTrue(run(1, ask).isEmpty())
    }

    @Test fun permissionIsReported() {
        val out = run(0, GenCodeEvent.PermissionAsked("per_1", "root", "bash", listOf("rm -rf build")))
        assertEquals(listOf(ChatAlert.Permission("root", "per_1", "bash", "rm -rf build")), out)
    }
}
