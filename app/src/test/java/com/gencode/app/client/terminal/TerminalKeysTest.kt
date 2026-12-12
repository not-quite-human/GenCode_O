package com.gencode.app.client.terminal

import com.gencode.app.client.terminal.data.TerminalKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalKeysTest {
    @Test fun ctrlCodes() {
        assertEquals("\u0003", TerminalKeys.ctrl('c'))
        assertEquals("\u0004", TerminalKeys.ctrl('D'))
        assertEquals("\u001b", TerminalKeys.ctrl('['))
        assertEquals("\u001a", TerminalKeys.ctrl('z'))
        assertNull(TerminalKeys.ctrl('1'))
    }

    @Test fun diffSendsOnlyChanges() {
        assertEquals("s", TerminalKeys.diff("l", "ls"))
        assertEquals("\u007f", TerminalKeys.diff("lss", "ls"))
        // Klavye kelimeyi düzeltti: "teh" → "the"
        assertEquals("\u007f\u007fhe", TerminalKeys.diff("teh", "the"))
        assertEquals("\r", TerminalKeys.diff("ls", "ls\n"))
        assertEquals("", TerminalKeys.diff("a", "a"))
    }
}
