package io.github.dandidev.sshc.terminal.internal

import kotlin.test.Test
import kotlin.test.assertEquals

/** How a line is wrapped to the width of a screen. */
class ScreenTextTest {
    private val paint = "\u001b[31malice\u001b[0m"

    @Test
    fun `a text that fits stays one line`() = assertEquals(listOf("$paint: hi"), wrapToWidth("$paint: hi", 9))

    @Test
    fun `a long text breaks between words`() =
        assertEquals(listOf("aaa bbb", "ccc"), wrapToWidth("aaa bbb ccc", 7))

    @Test
    fun `a word longer than the width is cut`() =
        assertEquals(listOf("abcd", "efgh", "ij"), wrapToWidth("abcdefghij", 4))

    @Test
    fun `colors take no columns`() =
        assertEquals(listOf("$paint: hi", "there"), wrapToWidth("$paint: hi there", 9))

    @Test
    fun `an accented letter takes one column`() =
        assertEquals(listOf("árvíz", "tűrő"), wrapToWidth("árvíz tűrő", 5))

    @Test
    fun `a width of one puts every letter on its own line`() =
        assertEquals(listOf("a", "b", "c"), wrapToWidth("ab c", 1))

}
