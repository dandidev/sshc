package io.github.dandidev.sshc.terminal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One terminal on its own: its commands, its prompt, and how it shows text. */
class TerminalTest {
    private val screen = StringBuilder()
    private val terminal = Terminal { screen.append(it) }
    private val prompt = StyledText(Span("alice", TextColor.RED), Span(": "))

    private fun read(): String = screen.toString().also { screen.clear() }

    private fun command(line: String): String {
        assertTrue(terminal.tryHandleCommand(line), line)
        return read()
    }

    @Test
    fun `width with a number sets it and alone asks the terminal`() {
        assertEquals("* width set to 120\r\n", command("/width 120"))
        assertEquals("* width set to 1\r\n", command("/width 1"))
        assertEquals("* width set to 10000\r\n", command("/width 10000"))
        assertEquals("* press Enter to send your terminal size\r\n", command("/width"))
        assertEquals("* press Enter to send your terminal size\r\n", command("/width   "))
    }

    @Test
    fun `width outside the limits or not a number asks for usage`() {
        for (argument in listOf("0", "10001", "-5", "abc", "12x", "99999999999999999999")) {
            assertEquals("* usage: /width [columns]\r\n", command("/width $argument"), argument)
        }
    }

    @Test
    fun `rlwrap takes on or off in any case`() {
        assertEquals("* rlwrap on\r\n", command("/rlwrap on"))
        assertEquals("* rlwrap off\r\n", command("/rlwrap off"))
        assertEquals("* rlwrap on\r\n", command("/rlwrap ON"))
    }

    @Test
    fun `rlwrap without on or off asks for usage`() {
        for (argument in listOf("", "maybe", "on off")) {
            assertEquals("* usage: /rlwrap on|off\r\n", command("/rlwrap $argument"), argument)
        }
    }

    @Test
    fun `other lines are not the terminal's`() {
        for (line in listOf("hello", "/widthx", "//width 40", "/nick bob", "/rlwrapon")) {
            assertFalse(terminal.tryHandleCommand(line), line)
        }
        assertEquals("", read())
    }

    @Test
    fun `a read gives the finished lines and whether a line ended`() {
        val input = terminal.read("one\r\ntwo\r\nthr".encodeToByteArray())
        assertEquals(listOf("one", "two"), input.lines)
        assertTrue(input.hasLineEnd)
        assertFalse(terminal.read("ee".encodeToByteArray()).hasLineEnd)
    }

    @Test
    fun `every color has its own code`() {
        val codes = TextColor.entries.map { color ->
            terminal.prompt(StyledText(Span("x", color)))
            read()
        }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test
    fun `before the first prompt an event is followed by one`() {
        terminal.write(listOf(StyledText(Span("Welcome"))), Placement.Event(prompt))
        assertEquals("Welcome\r\n\u001b[31malice\u001b[0m: ", read())
    }

    @Test
    fun `after the prompt an event goes above the typed line`() {
        terminal.prompt(prompt)
        read()
        terminal.write(listOf(StyledText(Span("hi"))), Placement.Event(prompt))
        val written = read()
        assertTrue(written.contains("hi") && !written.contains("alice"), written)
        assertTrue(written.startsWith("\u001bD"), written)
    }

    @Test
    fun `a reply is written in one piece where the cursor is`() {
        val pieces = mutableListOf<String>()
        Terminal { pieces += it }.write(listOf(StyledText(Span("one")), StyledText(Span("two"))), Placement.Reply)
        assertEquals(listOf("one\r\ntwo\r\n"), pieces)
    }

    @Test
    fun `the last lines start on a line of its own`() {
        terminal.write(listOf(StyledText(Span("bye"))), Placement.Last)
        assertEquals("\r\nbye\r\n", read())
        terminal.write(emptyList(), Placement.Last)
        assertEquals("\r\n", read())
    }

    @Test
    fun `no lines write nothing as a reply or an event`() {
        terminal.write(emptyList(), Placement.Reply)
        terminal.write(emptyList(), Placement.Event(prompt))
        assertEquals("", read())
    }
}
