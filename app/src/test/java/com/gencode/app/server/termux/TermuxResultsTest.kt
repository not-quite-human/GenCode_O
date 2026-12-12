package com.gencode.app.server.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxResultsTest {
    @Test
    fun errMinusOne_isSuccess() {
        val r = TermuxResults.interpret(err = -1, errmsg = "", exitCode = 0, stdout = "TERMUX_OK\n", stderr = "")
        assertTrue(r is CommandResult.Finished)
        assertEquals("TERMUX_OK\n", (r as CommandResult.Finished).stdout)
    }

    @Test
    fun errZero_isSuccess() {
        assertTrue(TermuxResults.interpret(0, "", 0, "", "") is CommandResult.Finished)
    }

    @Test
    fun positiveErr_isFailure() {
        val r = TermuxResults.interpret(1, "boom", -1, "", "")
        assertEquals(FailureReason.TERMUX_ERROR, (r as CommandResult.Failed).reason)
        assertEquals("boom", r.detail)
    }

    @Test
    fun externalAppsError_isDetected() {
        val r = TermuxResults.interpret(1, "set allow-external-apps to true", -1, "", "")
        assertEquals(FailureReason.EXTERNAL_APPS_DISABLED, (r as CommandResult.Failed).reason)
    }
}
