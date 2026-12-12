package com.gencode.app.client.terminal

import com.gencode.app.client.terminal.data.TerminalEmulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalEmulatorTest {
    private fun term(cols: Int = 20, rows: Int = 5) = TerminalEmulator(cols, rows)

    private fun TerminalEmulator.lines() = screenText().lines()

    @Test fun printsAndHandlesCrLf() {
        val t = term()
        t.feed("merhaba\r\ndünya")
        assertEquals("merhaba", t.lines()[0])
        assertEquals("dünya", t.lines()[1])
        val s = t.snapshot()
        assertEquals(1, s.cursorRow)
        assertEquals(5, s.cursorCol)
    }

    @Test fun wrapsAtEndOfLineOnlyWhenNextCharArrives() {
        val t = term(cols = 10)
        t.feed("0123456789")
        assertEquals(0, t.snapshot().cursorRow)
        t.feed("X")
        assertEquals("0123456789", t.lines()[0])
        assertEquals("X", t.lines()[1])
    }

    @Test fun scrollingPushesLinesToHistory() {
        val t = term(rows = 4)
        t.feed((1..6).joinToString("\r\n") { "satir$it" })
        assertEquals(listOf("satir3", "satir4", "satir5", "satir6"), t.lines())
        val s = t.snapshot()
        assertEquals("satir1", s.rows.first().text)
        assertEquals(6, s.rows.size)
        assertEquals(5, s.cursorRow)
    }

    @Test fun cursorMovementAndErase() {
        val t = term()
        t.feed("abcdef\u001b[3D\u001b[K")
        assertEquals("abc", t.lines()[0])
        t.feed("\u001b[2;5HZ")
        assertEquals("    Z", t.lines()[1])
        t.feed("\u001b[2J")
        assertTrue(t.lines().all { it.isEmpty() })
    }

    @Test fun backspaceAndClearLineLikeBashEditing() {
        val t = term()
        t.feed("$ lss\b \b")
        assertEquals("$ ls", t.lines()[0])
    }

    @Test fun sgrColorsBecomeRuns() {
        val t = term()
        t.feed("\u001b[1;32mok\u001b[0m düz \u001b[38;5;208mX\u001b[38;2;1;2;3mY\u001b[m")
        val runs = t.snapshot().rows[0].runs
        assertEquals(TerminalEmulator.Style(fg = 2, bold = true), runs[0].style)
        assertEquals(0 to 2, runs[0].start to runs[0].end)
        assertEquals(208, runs[1].style.fg)
        assertEquals(TerminalEmulator.RGB_FLAG or 0x010203, runs[2].style.fg)
    }

    @Test fun alternateScreenRestoresMainScreen() {
        val t = term()
        t.feed("kabuk")
        t.feed("\u001b[?1049h\u001b[Hvim ekranı")
        assertEquals("vim ekranı", t.lines()[0])
        t.feed("\u001b[?1049l")
        assertEquals("kabuk", t.lines()[0])
        assertEquals(5, t.snapshot().cursorCol)
    }

    @Test fun oscTitleIsIgnoredAndCursorCanHide() {
        val t = term()
        t.feed("\u001b]0;baslik\u0007a\u001b]2;x\u001b\\b\u001b[?25l")
        assertEquals("ab", t.lines()[0])
        assertFalse(t.snapshot().cursorVisible)
    }

    @Test fun scrollRegionKeepsHeaderAndFooter() {
        val t = term(rows = 5)
        t.feed("UST\u001b[5;1HALT\u001b[2;4r\u001b[4;1H1\r\n2\r\n3")
        val l = t.lines()
        assertEquals("UST", l[0])
        assertEquals("ALT", l[4])
        assertEquals("3", l[3])
    }

    @Test fun insertAndDeleteChars() {
        val t = term()
        t.feed("abcdef\r\u001b[2C\u001b[2P")
        assertEquals("abef", t.lines()[0])
        t.feed("\u001b[1@")
        assertEquals("ab ef", t.lines()[0])
    }

    @Test fun resizeKeepsBottomAndClampsCursor() {
        val t = term(cols = 20, rows = 5)
        t.feed("1\r\n2\r\n3\r\n4\r\n5")
        t.resize(12, 4)
        assertEquals(listOf("2", "3", "4", "5"), t.lines())
        assertEquals(12, t.cols)
        assertEquals(3, t.snapshot().cursorRow - (t.snapshot().rows.size - 4))
        // En az 4 satır: daha küçük istekler 4'e yükseltilir.
        t.resize(12, 2)
        assertEquals(4, t.rows)
    }
}
