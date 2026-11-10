package io.github.dandidev.sshc.terminal.internal

import kotlin.test.Test
import kotlin.test.assertEquals

/** Which keystrokes count as text, and which terminal answers are kept. */
class EscapeFilterTest {
    private fun filter(input: String, f: EscapeFilter = EscapeFilter()) = input.filter(f::tryPassChar)

    @Test
    fun `drops arrow and function keys`() {
        assertEquals("hello", filter("\u001b[Ahe\u001b[1;5Cll\u001bOPo"))
        assertEquals("x", filter("\u001b[200~x"))
    }

    @Test
    fun `a cursor position report is swallowed and kept for the reader`() {
        val f = EscapeFilter()
        assertEquals("ab", filter("a\u001b[40;120Rb", f))
        assertEquals(InputEvent.CursorPosition(40, 120), f.takeCursorPositionOrNull())
        assertEquals(null, f.takeCursorPositionOrNull())
    }

    @Test
    fun `other sequences are no cursor position`() {
        for (sequence in listOf("\u001b[A", "\u001b[1;5C", "\u001b[5R", "\u001b[1;2;3R", "\u001b[;5R", "\u001b[1;99999999999999R", "\u001b[1;" + "0".repeat(30) + "5R")) {
            val f = EscapeFilter()
            assertEquals("", filter(sequence, f), sequence)
            assertEquals(null, f.takeCursorPositionOrNull(), sequence)
        }
    }

    @Test
    fun `a cursor position report can span two reads`() {
        val f = EscapeFilter()
        assertEquals("", filter("\u001b[24;", f))
        assertEquals(null, f.takeCursorPositionOrNull())
        assertEquals("", filter("80R", f))
        assertEquals(InputEvent.CursorPosition(24, 80), f.takeCursorPositionOrNull())
    }

    @Test
    fun `drops alt key`() = assertEquals("b", filter("\u001bab"))

    @Test
    fun `sequence can span two reads`() {
        val f = EscapeFilter()
        assertEquals("a", filter("a\u001b[", f))
        assertEquals("b", filter("Ab", f))
    }

    @Test
    fun `control chars end aSequence`() {
        assertEquals("\r", filter("\u001b\r"))
        assertEquals("\u0003x", filter("\u001b[12\u0003x"))
    }
}
