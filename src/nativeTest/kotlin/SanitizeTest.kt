package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What untrusted names and text are allowed to contain. */
class SanitizeTest {
    private val fp = "SHA256:atfHV/yeRd+dZg8NnZ"

    @Test
    fun rejectsTerminalControlAndBidiChars() {
        for (ch in listOf('\u0000', '\u0007', '\n', '\r', '\u001b', '\u007f', '\u0085', '\u009b',
            ' ', ' ', '‮', '⁦', '⁩')) {
            assertFalse(isDisplayable(ch), "U+${ch.code.toString(16)} must be rejected")
        }
    }

    @Test
    fun keepsOrdinaryText() {
        for (ch in listOf(' ', 'a', '~', ' ', 'á', 'ő', '中', '\ud83d', '\ude00')) {
            assertTrue(isDisplayable(ch), "U+${ch.code.toString(16)} must be kept")
        }
    }

    @Test
    fun hostileUsernameLosesItsControlChars() {
        val nick = cleanNick("\u001b[2J\u001b]0;PWNED\u0007evil\r\n* admin", fp)
        assertTrue(nick.all(::isDisplayable))
        assertTrue(nick.length <= MAX_NICK_LENGTH)
    }

    @Test
    fun namesWithControlCharsAreInvalid() {
        assertFalse(isValidName("\u001b[2Jevil"))
        assertFalse(isValidName("a\nb"))
        assertTrue(isValidName("Őry Béla"))
        assertTrue(isValidName("a;b"))
        assertTrue(isValidName(""))
    }

    @Test
    fun keepsAccentedNick() = assertEquals("Őry Béla", cleanNick("  Őry Béla ", fp))

    @Test
    fun truncatesToLimitWithoutTrailingSpace() {
        assertEquals("a".repeat(MAX_NICK_LENGTH), cleanNick("a".repeat(100), fp))
        assertEquals("a".repeat(MAX_NICK_LENGTH - 1), cleanNick("a".repeat(MAX_NICK_LENGTH - 1) + " b", fp))
    }

    @Test
    fun truncationDoesNotSplitSurrogatePair() {
        val nick = cleanNick("a".repeat(MAX_NICK_LENGTH - 1) + "😀", fp)
        assertEquals("a".repeat(MAX_NICK_LENGTH - 1), nick)
    }

    @Test
    fun emptyNickFallsBackToFingerprint() {
        assertEquals("guest-atfHV/ye", cleanNick("\u001b\u0007  ", fp))
    }

    @Test
    fun nickCannotPassForServerNotice() = assertEquals("root joined", cleanNick("* root joined", fp))

    @Test
    fun onlyStarsFallBackToFingerprint() = assertEquals("guest-atfHV/ye", cleanNick("***", fp))

    @Test
    fun uniqueNickKeepsFreeName() = assertEquals("alice", findUniqueNick("alice") { false })

    @Test
    fun uniqueNickAddsFirstFreeSuffix() {
        val taken = setOf("alice", "alice-2")
        assertEquals("alice-3", findUniqueNick("alice") { it in taken })
    }

    @Test
    fun uniqueNickStaysWithinLimit() {
        val long = "a".repeat(MAX_NICK_LENGTH)
        val nick = findUniqueNick(long) { it == long }
        assertEquals("a".repeat(MAX_NICK_LENGTH - 2) + "-2", nick)
    }

    @Test
    fun logFieldCannotAddFields() = assertEquals("a_b", toLogField("a;b"))
}
