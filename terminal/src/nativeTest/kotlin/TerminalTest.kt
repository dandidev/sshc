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
    fun `before the first prompt text is followed by one`() {
        terminal.show(listOf(StyledText(Span("Welcome"))), prompt)
        assertEquals("Welcome\r\n\u001b[31malice\u001b[0m: ", read())
    }

    @Test
    fun `several lines are written in one piece`() {
        val pieces = mutableListOf<String>()
        Terminal { pieces += it }.writeLines(listOf("one", "two"))
        assertEquals(listOf("one\r\ntwo\r\n"), pieces)
    }
}
