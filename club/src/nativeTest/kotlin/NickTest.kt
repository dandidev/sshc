package io.github.dandidev.sshc.club

import io.github.dandidev.sshc.text.Text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Zero-width and other format characters show as nothing, so they could make two nicks look the same.
private val INVISIBLE = listOf('­', '​', '‌', '‍', '‎', '‏', '⁠', '﻿', '؜')

// Characters a terminal could act on, or that could fake or reorder a line.
private val DANGEROUS = listOf('\u0000', '\u0007', '\t', '\n', '\r', '\u001b', '\u007f', '\u0085', '\u009b', ' ', '‮', '⁦')

/** The one rule for a nick: a name is a nick as it is, or it is refused; nothing is tidied. */
class NickTest {
    private fun isAllowed(nick: Text, reservedFirst: Char = '*') = Nick.ofOrNull(nick, reservedFirst) != null

    private fun isAllowed(nick: String) = isAllowed(Text.of(nick))

    @Test
    fun `a nick is the name it was made of`() {
        assertEquals("Őry Béla", Nick.ofOrNull(Text.of("Őry Béla"), '*').toString())
        assertEquals(Nick.ofOrNull(Text.of("alice"), '*'), Nick.ofOrNull(Text.of("alice"), '*'))
    }

    @Test
    fun `a name of visible characters is a nick as it is`() {
        for (nick in listOf("alice", "Őry Béla", "a;b,c.d_e@f-g", "张伟", "Δημήτρης", "é", "👍", "a b")) {
            assertTrue(isAllowed(nick), nick)
        }
    }

    @Test
    fun `an empty name is refused`() = assertFalse(isAllowed(""))

    @Test
    fun `a name with a character a terminal could act on is refused`() {
        for (ch in DANGEROUS) assertFalse(isAllowed("ali${ch}ce"), "U+${ch.code.toString(16)}")
    }

    @Test
    fun `a name with an invisible character is refused`() {
        for (ch in INVISIBLE) {
            assertFalse(isAllowed("ali${ch}ce"), "U+${ch.code.toString(16)} inside")
            assertFalse(isAllowed("alice$ch"), "U+${ch.code.toString(16)} at the end")
        }
    }

    @Test
    fun `a name with an invisible character above U+FFFF is refused`() {
        assertFalse(isAllowed("alice󠁁"), "the tag character U+E0041")
        assertFalse(isAllowed("alice󠀁"), "the language tag U+E0001")
    }

    @Test
    fun `a name with half of a surrogate pair is refused`() {
        assertFalse(isAllowed("alice\uD83D"), "a high surrogate alone")
        assertFalse(isAllowed("\uDE00alice"), "a low surrogate alone")
    }

    @Test
    fun `a name that held a byte that is no UTF-8 is refused`() {
        assertFalse(isAllowed(Text.ofBytes(byteArrayOf(0x61, 0xFF.toByte(), 0x62))))
        assertFalse(isAllowed(Text.of("ali�ce")), "as it can't be told from the replacement character")
    }

    @Test
    fun `a name of the most characters is a nick and one more is refused`() {
        assertTrue(isAllowed("a".repeat(Nick.MAX_LENGTH)))
        assertFalse(isAllowed("a".repeat(Nick.MAX_LENGTH + 1)))
    }

    @Test
    fun `an emoji counts as one character`() {
        assertTrue(isAllowed("a".repeat(Nick.MAX_LENGTH - 1) + "😀"))
        assertFalse(isAllowed("a".repeat(Nick.MAX_LENGTH) + "😀"))
    }

    @Test
    fun `a name that starts or ends with a space is refused`() {
        assertFalse(isAllowed(" alice"))
        assertFalse(isAllowed("alice "))
        assertFalse(isAllowed(" alice"), "a no-break space")
    }

    @Test
    fun `a name that starts with a star is refused as it would pass for a server notice`() {
        assertFalse(isAllowed("* root joined"))
        assertFalse(isAllowed("*alice"))
        assertTrue(isAllowed("alice*"))
    }

    @Test
    fun `the character reserved is the one given`() {
        assertFalse(isAllowed(Text.of("#alice"), reservedFirst = '#'))
        assertTrue(isAllowed(Text.of("*alice"), reservedFirst = '#'))
    }

    @Test
    fun `two nicks that differ only in letter case are the same name but not equal`() {
        fun nick(name: String) = checkNotNull(Nick.ofOrNull(Text.of(name), '*'))
        assertTrue(nick("Alice").isSameNameAs(nick("alice")))
        assertTrue(nick("ŐRY").isSameNameAs(nick("őry")))
        assertFalse(nick("alice").isSameNameAs(nick("alicia")))
        assertFalse(nick("Alice") == nick("alice"))
    }
}
