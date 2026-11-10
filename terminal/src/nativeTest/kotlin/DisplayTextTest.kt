package io.github.dandidev.sshc.terminal

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What may reach a terminal. */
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
}
