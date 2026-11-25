package io.github.dandidev.sshc.terminal

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import io.github.dandidev.sshc.terminal.DisplayText.isInvisible
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What may reach a terminal, and what shows as nothing. */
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
    fun `finds the characters that show as nothing`() {
        // zero-width space, non-joiner, joiner, word joiner, soft hyphen, byte order mark, direction marks, an Arabic letter mark
        for (ch in listOf('\u200B', '\u200C', '\u200D', '\u2060', '\u00AD', '\uFEFF', '\u200E', '\u200F', '\u061C')) {
            assertTrue(isInvisible(ch), "U+${ch.code.toString(16)} shows as nothing")
        }
    }

    @Test
    fun `finds that letters and digits and signs and spaces show`() {
        for (ch in listOf('a', 'Z', '0', '@', ';', ',', '.', '_', '-', '\\', ' ', 'é', 'ő', '中', 'а', '\u0301')) {
            assertFalse(isInvisible(ch), "U+${ch.code.toString(16)} shows")
        }
    }
}
