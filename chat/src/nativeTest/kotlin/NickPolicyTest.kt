package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What untrusted names are allowed to contain. */
class NickPolicyTest {
    private val fp = "SHA256:atfHV/yeRd+dZg8NnZ"

    @Test
    fun `hostile username loses its control chars`() {
        val nick = NickPolicy.cleanNick("\u001b[2J\u001b]0;PWNED\u0007evil\r\n* admin", fp)
        assertTrue(nick.all(::isDisplayable))
        assertTrue(nick.length <= MAX_NICK_LENGTH)
    }

    @Test
    fun `names with control chars are invalid`() {
        assertFalse(NickPolicy.isValidName("\u001b[2Jevil"))
        assertFalse(NickPolicy.isValidName("a\nb"))
        assertTrue(NickPolicy.isValidName("Őry Béla"))
        assertTrue(NickPolicy.isValidName("a;b"))
        assertTrue(NickPolicy.isValidName(""))
    }

    @Test
    fun `keeps accented nick`() = assertEquals("Őry Béla", NickPolicy.cleanNick("  Őry Béla ", fp))

    @Test
    fun `truncates to limit without trailing space`() {
        assertEquals("a".repeat(MAX_NICK_LENGTH), NickPolicy.cleanNick("a".repeat(100), fp))
        assertEquals("a".repeat(MAX_NICK_LENGTH - 1), NickPolicy.cleanNick("a".repeat(MAX_NICK_LENGTH - 1) + " b", fp))
    }

    @Test
    fun `truncation does not split surrogate pair`() {
        val nick = NickPolicy.cleanNick("a".repeat(MAX_NICK_LENGTH - 1) + "😀", fp)
        assertEquals("a".repeat(MAX_NICK_LENGTH - 1), nick)
    }

    @Test
    fun `empty nick falls back to fingerprint`() {
        assertEquals("guest-atfHV/ye", NickPolicy.cleanNick("\u001b\u0007  ", fp))
    }

    @Test
    fun `nick cannot pass for server notice`() = assertEquals("root joined", NickPolicy.cleanNick("* root joined", fp))

    @Test
    fun `only stars fall back to fingerprint`() = assertEquals("guest-atfHV/ye", NickPolicy.cleanNick("***", fp))

    @Test
    fun `unique nick keeps free name`() = assertEquals("alice", NickPolicy.uniqueNick("alice") { false })

    @Test
    fun `unique nick adds first free suffix`() {
        val taken = setOf("alice", "alice-2")
        assertEquals("alice-3", NickPolicy.uniqueNick("alice") { it in taken })
    }

    @Test
    fun `unique nick stays within limit`() {
        val long = "a".repeat(MAX_NICK_LENGTH)
        val nick = NickPolicy.uniqueNick(long) { it == long }
        assertEquals("a".repeat(MAX_NICK_LENGTH - 2) + "-2", nick)
    }
}
