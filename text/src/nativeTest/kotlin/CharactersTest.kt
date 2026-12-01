package io.github.dandidev.sshc.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What counts as one character. */
class CharactersTest {
    @Test
    fun `a surrogate pair is one character`() {
        assertEquals(0, Characters.count(""))
        assertEquals(3, Characters.count("abc"))
        assertEquals(3, Characters.count("a😀b"))
    }

    @Test
    fun `half a pair is a character of its own`() {
        assertEquals(2, Characters.count("a\uD83D"), "a first half at the end")
        assertEquals(2, Characters.count("\uDE00a"), "a second half alone")
        assertEquals(2, Characters.count("\uD83D\uD83D"), "two first halves")
    }

    @Test
    fun `a character ends after one char or after both halves of a pair`() {
        val text = "a😀\uD83D"
        assertEquals(1, Characters.endAt(text, 0))
        assertEquals(3, Characters.endAt(text, 1))
        assertEquals(4, Characters.endAt(text, 3))
    }

    @Test
    fun `only a first half at the end is a cut pair`() {
        assertTrue(Characters.isCutAtEnd("a\uD83D"))
        assertFalse(Characters.isCutAtEnd("a😀"))
        assertFalse(Characters.isCutAtEnd("a"))
        assertFalse(Characters.isCutAtEnd(""))
    }
}
