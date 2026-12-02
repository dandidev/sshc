package io.github.dandidev.sshc.text.internal

import io.github.dandidev.sshc.text.internal.DisplayText.isDisplayable
import io.github.dandidev.sshc.text.internal.DisplayText.isVisible
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What may reach a terminal, and what shows. */
class DisplayTextTest {
    @Test
    fun `rejects terminal control and bidi chars`() {
        for (ch in listOf('\u0000', '\u0007', '\n', '\r', '\u001b', '\u007f', '\u0085', '\u009b',
            ' ', ' ', '‮', '⁦', '⁩')) {
            assertFalse(isDisplayable(ch), "U+${ch.code.toString(16)} must be rejected")
        }
    }

    @Test
    fun `keeps ordinary text`() {
        for (ch in listOf(' ', 'a', '~', ' ', 'á', 'ő', '中', '\ud83d', '\ude00')) {
            assertTrue(isDisplayable(ch), "U+${ch.code.toString(16)} must be kept")
        }
    }

    @Test
    fun `finds that a text with a character that shows as nothing is not visible`() {
        // zero-width space, non-joiner, joiner, word joiner, soft hyphen, byte order mark, direction marks, an Arabic letter mark
        for (ch in listOf('\u200B', '\u200C', '\u200D', '\u2060', '\u00AD', '\uFEFF', '\u200E', '\u200F', '\u061C')) {
            assertFalse(isVisible("a${ch}b"), "U+${ch.code.toString(16)} shows as nothing")
        }
    }

    @Test
    fun `finds that a text with a character that may not be shown is not visible`() {
        for (ch in listOf('\u0007', '\n', '\u001b', '\u009b', '\u2028', '\u202E', '\u2066')) {
            assertFalse(isVisible("a${ch}b"), "U+${ch.code.toString(16)}")
        }
    }

    @Test
    fun `judges a character above U+FFFF as one`() {
        assertTrue(isVisible("😀"), "an emoji")
        assertFalse(isVisible("a\uDB40\uDC41"), "the tag character U+E0041")
        assertFalse(isVisible("a\uDB40\uDC01"), "the language tag U+E0001")
        assertFalse(isVisible("a\uD834\uDD73"), "a musical format control U+1D173")
    }

    @Test
    fun `finds half of a surrogate pair not visible`() {
        assertFalse(isVisible("a\uD83D"))
        assertFalse(isVisible("\uDE00a"))
    }

    @Test
    fun `finds letters and digits and signs and spaces visible`() {
        for (text in listOf("a", "Z", "0", "@", ";", ",", ".", "_", "-", "\\", " ", "é", "ő", "中", "а", "e\u0301", "a b")) {
            assertTrue(isVisible(text), text)
        }
    }
}
