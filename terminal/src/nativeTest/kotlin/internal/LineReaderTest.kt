package io.github.dandidev.sshc.terminal.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the server makes of the bytes a client sends, however oddly they arrive. */
class LineReaderTest {
    private val reader = LineReader()

    private fun read(text: String) = textsOf(reader.read(text.encodeToByteArray()))

    private fun textsOf(events: List<InputEvent>) = events.map { (it as InputEvent.Line).text }

    @Test
    fun `a line ends at a newline or a carriage return`() {
        assertEquals(listOf("a", "b", "c"), read("a\nb\rc\r\n"))
    }

    @Test
    fun `a line end is found even in an empty line`() {
        assertTrue(containsLineEnd("\r".encodeToByteArray()))
        assertTrue(containsLineEnd("a\nb".encodeToByteArray()))
        assertFalse(containsLineEnd("abc".encodeToByteArray()))
        assertFalse(containsLineEnd("árvíztűrő 中 😀".encodeToByteArray()))
    }

    @Test
    fun `an unfinished line waits for its end`() {
        assertEquals(emptyList(), read("hel"))
        assertEquals(listOf("hello"), read("lo\n"))
    }

    @Test
    fun `empty lines and surrounding spaces are dropped`() {
        assertEquals(listOf("x"), read("\n   \n  x  \n"))
    }

    @Test
    fun `a character split across reads arrives whole`() {
        val bytes = "á\n".encodeToByteArray()
        assertEquals(emptyList(), textsOf(reader.read(bytes.copyOfRange(0, 1))))
        assertEquals(listOf("á"), textsOf(reader.read(bytes.copyOfRange(1, bytes.size))))
    }

    @Test
    fun `terminal codes and control characters are removed`() {
        assertEquals(listOf("hello"), read("\u001b[Ahe\u0007l\u0003lo\u009b\n"))
    }

    @Test
    fun `a cursor position report comes in order with the lines`() {
        val events = reader.read("a\n\u001b[3;80Rb\n".encodeToByteArray())
        assertEquals(listOf(InputEvent.Line("a"), InputEvent.CursorPosition(3, 80), InputEvent.Line("b")), events)
    }

    @Test
    fun `a long line is cut at the limit`() {
        assertEquals(listOf("x".repeat(MAX_LINE_LENGTH)), read("x".repeat(MAX_LINE_LENGTH + 500) + "\n"))
    }

    @Test
    fun `the limit does not leave half a character`() {
        val line = "x".repeat(MAX_LINE_LENGTH - 1) + "😀"
        assertEquals(listOf("x".repeat(MAX_LINE_LENGTH - 1)), read(line + "\n"))
    }
}
