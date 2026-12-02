package com.gencode.app.server.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxCommandsTest {
    private val c = TermuxBridgeConfig()

    @Test
    fun displayCommand_matchesProjectSpec() {
        assertEquals(
            "proot-distro login ubuntu -- opencode serve --hostname 127.0.0.1 --port 4096",
            TermuxCommands.displayCommand(c),
        )
    }

    @Test
    fun start_isDetachedAndLoopbackOnly() {
        val s = TermuxCommands.start(c)
        assertTrue(s.startsWith("proot-distro login ubuntu --detach"))
        assertTrue(s.contains("opencode serve --hostname 127.0.0.1 --port 4096"))
        assertFalse(s.contains("0.0.0.0"))
        assertFalse(s.contains("OPENCODE_PASSWORD"))
    }

    @Test
    fun start_passesPasswordQuoted() {
        val s = TermuxCommands.start(c.copy(password = "a'b c"))
        assertTrue(s.contains("-e 'OPENCODE_PASSWORD=a'\\''b c'"))
    }

    @Test
    fun overrides_areUsedVerbatim() {
        assertEquals("echo x", TermuxCommands.start(c.copy(startCommandOverride = "echo x")))
        assertEquals("echo y", TermuxCommands.stop(c.copy(stopCommandOverride = "echo y")))
        assertEquals("proot-distro kill ubuntu", TermuxCommands.stop(c))
    }

    @Test
    fun config_rejectsNonLoopbackHost() {
        assertThrows(IllegalArgumentException::class.java) { TermuxBridgeConfig(host = "0.0.0.0") }
        assertThrows(IllegalArgumentException::class.java) { TermuxBridgeConfig(host = "100.64.0.1") }
        assertThrows(IllegalArgumentException::class.java) { TermuxBridgeConfig(distro = "ub; rm -rf ~") }
    }

    @Test
    fun parseSetupMarkers_readsMarkers() {
        val m = TermuxCommands.parseSetupMarkers("TERMUX_OK\nPD_OK\nDISTRO_OK\n")
        assertTrue(m.proot); assertTrue(m.distro); assertFalse(m.openCode)
        val none = TermuxCommands.parseSetupMarkers("TERMUX_OK\n")
        assertFalse(none.proot)
    }

    @Test
    fun shellQuote_escapesSingleQuotes() {
        assertEquals("'it'\\''s'", ShellQuote.single("it's"))
    }
}
