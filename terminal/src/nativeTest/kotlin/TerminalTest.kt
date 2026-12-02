package io.github.dandidev.sshc.terminal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One terminal on its own: its width and rlwrap mode, its prompt, and how it shows text. */
class TerminalTest {
    private val screen = StringBuilder()
    private var prompt = StyledText(TextSpan("alice", TextColor.RED), TextSpan(": "))
    private val terminal = Terminal(
        output = { screen.append(it) },
        prompt = { prompt },
        widthReport = { columns -> listOf(StyledText(TextSpan("size $columns"))) },
    )

    private fun take(): String = screen.toString().also { screen.clear() }

    // Returns the lines the terminal passes on for [text], all of them wanted.
    private fun type(text: String): List<String> {
        val lines = mutableListOf<String>()
        terminal.read(text.encodeToByteArray()) { lines.add(it) }
        return lines
    }

    @Test
    fun `a width in range is set and what follows wraps at it`() {
        for (columns in listOf(120, 10_000)) assertTrue(terminal.trySetWidth(columns), "$columns")
        assertEquals("", take())
        assertTrue(terminal.trySetWidth(1))
        terminal.show(listOf(StyledText(TextSpan("ab"))))
        assertEquals("a\r\nb\r\n", take())
    }

    @Test
    fun `a width out of range is refused and nothing is written`() {
        for (columns in listOf(0, 10_001, -5)) assertFalse(terminal.trySetWidth(columns), "$columns")
        assertEquals("", take())
    }

    @Test
    fun `asking for the width writes nothing until it asks after the next prompt`() {
        terminal.askWidth()
        assertEquals("", take())
        type("\r")
        assertTrue(take().endsWith("\u001b[6n\u001b8"))
    }

    @Test
    fun `an answered width is reported before the next prompt`() {
        terminal.askWidth()
        type("\r")
        take()
        type("\u001b[1;50R\r")
        assertEquals("size 50\r\n\r\u001b[K\u001b[31malice\u001b[0m: ", take())
    }

    @Test
    fun `a width that never came is reported before the next prompt`() {
        terminal.askWidth()
        type("\r")
        take()
        type("\r")
        assertEquals("size null\r\n\r\u001b[K\u001b[31malice\u001b[0m: ", take())
    }

    @Test
    fun `with rlwrap on an event replaces the typed line and off again goes above it`() {
        type("\r")
        take()
        terminal.turnRlwrapOn()
        terminal.showMeanwhile(listOf(StyledText(TextSpan("hi"))))
        assertEquals("\r\u001b[Khi\r\n\u001b[31malice\u001b[0m: ", take())
        terminal.turnRlwrapOff()
        terminal.showMeanwhile(listOf(StyledText(TextSpan("hi"))))
        assertTrue(take().startsWith("\u001bD"))
    }

    @Test
    fun `a read passes on the finished lines and ends with one prompt`() {
        assertEquals(listOf("one", "two"), type("one\r\ntwo\r\nthr"))
        assertEquals("\r\u001b[K\u001b[31malice\u001b[0m: ", take())
    }

    @Test
    fun `a read without an Enter writes no prompt`() {
        assertEquals(emptyList(), type("ee"))
        assertEquals("", take())
    }

    @Test
    fun `an empty line gets a prompt too`() {
        assertEquals(emptyList(), type("\r"))
        assertEquals("\r\u001b[K\u001b[31malice\u001b[0m: ", take())
    }

    @Test
    fun `a line that is the last wanted drops the rest and gets no prompt`() {
        val lines = mutableListOf<String>()
        terminal.read("one\r\ntwo\r\nthree\r\n".encodeToByteArray()) {
            lines += it
            it != "two"
        }
        assertEquals(listOf("one", "two"), lines)
        assertEquals("", take())
    }

    @Test
    fun `the prompt is the one that holds after the lines`() {
        terminal.read("rename\r".encodeToByteArray()) {
            prompt = StyledText(TextSpan("carol: "))
            true
        }
        assertEquals("\r\u001b[Kcarol: ", take())
    }

    @Test
    fun `every color has its own code`() {
        val codes = TextColor.entries.map { color ->
            prompt = StyledText(TextSpan("x", color))
            type("\r")
            take()
        }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test
    fun `before the first prompt an event is followed by one`() {
        terminal.showMeanwhile(listOf(StyledText(TextSpan("Welcome"))))
        assertEquals("Welcome\r\n\u001b[31malice\u001b[0m: ", take())
    }

    @Test
    fun `after the prompt an event goes above the typed line`() {
        type("\r")
        take()
        terminal.showMeanwhile(listOf(StyledText(TextSpan("hi"))))
        val written = take()
        assertTrue(written.contains("hi") && !written.contains("alice"), written)
        assertTrue(written.startsWith("\u001bD"), written)
    }

    @Test
    fun `a reply is written in one piece where the cursor is`() {
        val pieces = mutableListOf<String>()
        Terminal(output = { pieces += it }).show(listOf(StyledText(TextSpan("one")), StyledText(TextSpan("two"))))
        assertEquals(listOf("one\r\ntwo\r\n"), pieces)
    }

    @Test
    fun `a reply wider than the terminal breaks at a space`() {
        terminal.trySetWidth(10)
        terminal.show(listOf(StyledText(TextSpan("* name is not allowed"))))
        assertEquals("* name is\r\nnot\r\nallowed\r\n", take())
    }

    @Test
    fun `the last lines start on a line of its own`() {
        terminal.showLast(listOf(StyledText(TextSpan("bye"))))
        assertEquals("\r\nbye\r\n", take())
        terminal.showLast()
        assertEquals("\r\n", take())
    }

    @Test
    fun `no lines write nothing as a reply or an event`() {
        terminal.show(emptyList())
        terminal.showMeanwhile(emptyList())
        assertEquals("", take())
    }
}
