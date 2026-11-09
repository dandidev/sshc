package io.github.dandidev.sshc.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What untrusted names and text are allowed to contain. */
class SanitizeTest {
    private val fp = "SHA256:atfHV/yeRd+dZg8NnZ"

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
    fun `hostile username loses its control chars`() {
        val nick = cleanNick("\u001b[2J\u001b]0;PWNED\u0007evil\r\n* admin", fp)
        assertTrue(nick.all(::isDisplayable))
        assertTrue(nick.length <= MAX_NICK_LENGTH)
    }

    @Test
    fun `names with control chars are invalid`() {
        assertFalse(isValidName("\u001b[2Jevil"))
        assertFalse(isValidName("a\nb"))
        assertTrue(isValidName("Őry Béla"))
        assertTrue(isValidName("a;b"))
        assertTrue(isValidName(""))
    }

    @Test
    fun `keeps accented nick`() = assertEquals("Őry Béla", cleanNick("  Őry Béla ", fp))

    @Test
    fun `truncates to limit without trailing space`() {
        assertEquals("a".repeat(MAX_NICK_LENGTH), cleanNick("a".repeat(100), fp))
        assertEquals("a".repeat(MAX_NICK_LENGTH - 1), cleanNick("a".repeat(MAX_NICK_LENGTH - 1) + " b", fp))
    }

    @Test
    fun `truncation does not split surrogate pair`() {
        val nick = cleanNick("a".repeat(MAX_NICK_LENGTH - 1) + "😀", fp)
        assertEquals("a".repeat(MAX_NICK_LENGTH - 1), nick)
    }

    @Test
    fun `empty nick falls back to fingerprint`() {
        assertEquals("guest-atfHV/ye", cleanNick("\u001b\u0007  ", fp))
    }

    @Test
    fun `nick cannot pass for server notice`() = assertEquals("root joined", cleanNick("* root joined", fp))

    @Test
    fun `only stars fall back to fingerprint`() = assertEquals("guest-atfHV/ye", cleanNick("***", fp))

    @Test
    fun `unique nick keeps free name`() = assertEquals("alice", findUniqueNick("alice") { false })

    @Test
    fun `unique nick adds first free suffix`() {
        val taken = setOf("alice", "alice-2")
        assertEquals("alice-3", findUniqueNick("alice") { it in taken })
    }

    @Test
    fun `unique nick stays within limit`() {
        val long = "a".repeat(MAX_NICK_LENGTH)
        val nick = findUniqueNick(long) { it == long }
        assertEquals("a".repeat(MAX_NICK_LENGTH - 2) + "-2", nick)
    }

    @Test
    fun `a log field cannot add fields`() = assertEquals("a_b", toLogField("a;b"))
}
