package io.github.dandidev.sshc.terminal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One terminal on its own: its width and rlwrap mode, its prompt, and how it shows text. */
class TerminalTest {
    private val screen = StringBuilder()
    private val terminal = Terminal { screen.append(it) }
    private val prompt = StyledText(Span("alice", TextColor.RED), Span(": "))

    private fun read(): String = screen.toString().also { screen.clear() }

    @Test
    fun `a width in range is set and confirmed`() {
        for (columns in listOf(120, 10_000)) {
            assertTrue(terminal.trySetWidth(columns), "$columns")
            assertEquals("* width set to $columns\r\n", read())
        }
        // The confirmation is a reply, so it is wrapped at the width it confirms.
        assertTrue(terminal.trySetWidth(1))
        assertEquals("*\r\nw\r\ni\r\nd\r\nt\r\nh\r\ns\r\ne\r\nt\r\nt\r\no\r\n1\r\n", read())
    }

    @Test
    fun `a width out of range is refused and nothing is written`() {
        for (columns in listOf(0, 10_001, -5)) assertFalse(terminal.trySetWidth(columns), "$columns")
        assertEquals("", read())
    }

    @Test
    fun `asking for the width tells to press Enter and asks after the next prompt`() {
        terminal.askWidth()
        assertEquals("* press Enter to send your terminal size\r\n", read())
        terminal.showPrompt(prompt)
        assertTrue(read().endsWith("\u001b[6n\u001b8"))
    }

    @Test
    fun `rlwrap is turned on and off`() {
        terminal.turnRlwrapOn()
        assertEquals("* rlwrap on\r\n", read())
        terminal.turnRlwrapOff()
        assertEquals("* rlwrap off\r\n", read())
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
            terminal.showPrompt(StyledText(Span("x", color)))
            read()
        }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test
    fun `before the first prompt an event is followed by one`() {
        terminal.show(listOf(StyledText(Span("Welcome"))), Placement.Meanwhile(prompt))
        assertEquals("Welcome\r\n\u001b[31malice\u001b[0m: ", read())
    }

    @Test
    fun `after the prompt an event goes above the typed line`() {
        terminal.showPrompt(prompt)
        read()
        terminal.show(listOf(StyledText(Span("hi"))), Placement.Meanwhile(prompt))
        val written = read()
        assertTrue(written.contains("hi") && !written.contains("alice"), written)
        assertTrue(written.startsWith("\u001bD"), written)
    }

    @Test
    fun `a reply is written in one piece where the cursor is`() {
        val pieces = mutableListOf<String>()
        Terminal { pieces += it }.show(listOf(StyledText(Span("one")), StyledText(Span("two"))), Placement.Reply)
        assertEquals(listOf("one\r\ntwo\r\n"), pieces)
    }

    @Test
    fun `a reply wider than the terminal breaks at a space`() {
        terminal.trySetWidth(10)
        read()
        terminal.show(listOf(StyledText(Span("* name is not allowed"))), Placement.Reply)
        assertEquals("* name is\r\nnot\r\nallowed\r\n", read())
    }

    @Test
    fun `the last lines start on a line of its own`() {
        terminal.show(listOf(StyledText(Span("bye"))), Placement.Last)
        assertEquals("\r\nbye\r\n", read())
        terminal.show(emptyList(), Placement.Last)
        assertEquals("\r\n", read())
    }

    @Test
    fun `no lines write nothing as a reply or an event`() {
        terminal.show(emptyList(), Placement.Reply)
        terminal.show(emptyList(), Placement.Meanwhile(prompt))
        assertEquals("", read())
    }
}
