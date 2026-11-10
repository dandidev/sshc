package io.github.dandidev.sshc.chat.internal

import kotlin.test.Test
import kotlin.test.assertEquals

/** How input lines become commands, and which keystrokes count as text. */
class InputTest {
    @Test
    fun `plain text is chat`() = assertEquals(ParsedLine.Say("hello /nick"), parseLine("hello /nick"))

    @Test
    fun `double slash sends literal slash`() = assertEquals(ParsedLine.Say("/etc/passwd"), parseLine("//etc/passwd"))

    @Test
    fun `unknown commands do not become chat`() {
        assertEquals(ParsedLine.Unknown("/foo"), parseLine("/foo secret"))
        assertEquals(ParsedLine.Unknown("/quitter"), parseLine("/quitter"))
        assertEquals(ParsedLine.Unknown("/"), parseLine("/"))
    }

    @Test
    fun `commands without argument ask for usage`() {
        assertEquals(ParsedLine.Usage("/nick <name>"), parseLine("/nick"))
        assertEquals(ParsedLine.Usage("/color <name>"), parseLine("/color   "))
    }

    @Test
    fun `parses commands`() {
        assertEquals(ParsedLine.Nick("Őry Béla"), parseLine("/nick   Őry Béla "))
        assertEquals(ParsedLine.Color("red"), parseLine("/color red"))
        assertEquals(ParsedLine.Quit, parseLine("/quit"))
        assertEquals(ParsedLine.Help, parseLine("/help"))
    }

    @Test
    fun `width with a number sets it and alone asks the terminal`() {
        assertEquals(ParsedLine.Width(120), parseLine("/width 120"))
        assertEquals(ParsedLine.Width(MIN_WIDTH), parseLine("/width $MIN_WIDTH"))
        assertEquals(ParsedLine.Width(MAX_WIDTH), parseLine("/width $MAX_WIDTH"))
        assertEquals(ParsedLine.AskWidth, parseLine("/width"))
        assertEquals(ParsedLine.AskWidth, parseLine("/width   "))
    }

    @Test
    fun `rlwrap takes on or off in any case`() {
        assertEquals(ParsedLine.Rlwrap(true), parseLine("/rlwrap on"))
        assertEquals(ParsedLine.Rlwrap(false), parseLine("/rlwrap off"))
        assertEquals(ParsedLine.Rlwrap(true), parseLine("/rlwrap ON"))
    }

    @Test
    fun `rlwrap without on or off asks for usage`() {
        for (argument in listOf("", "maybe", "on off", "1")) {
            assertEquals(ParsedLine.Usage("/rlwrap on|off"), parseLine("/rlwrap $argument"), argument)
        }
    }

    @Test
    fun `width outside the limits or not a number asks for usage`() {
        for (argument in listOf("${MIN_WIDTH - 1}", "${MAX_WIDTH + 1}", "-5", "abc", "12x", "99999999999999999999")) {
            assertEquals(ParsedLine.Usage("/width [columns]"), parseLine("/width $argument"), argument)
        }
    }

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
