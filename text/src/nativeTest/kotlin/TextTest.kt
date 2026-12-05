package io.github.dandidev.sshc.text

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Text as whoever uses the module sees it: what it holds, whether it shows, and how it is kept. */
class TextTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `a character ends after one char or after both halves of a pair`() {
        val text = "a👍b\uD83D" // a letter, a pair, a letter, half a pair at the end
        assertEquals(listOf(1, 3, 4, 5), listOf(0, 1, 3, 4).map { Text.characterEndAt(text, it) })
    }

    @Test
    fun `a text of visible characters is shown`() {
        for (text in listOf("alice", "Őry Béla", "张伟", "👍", "a b", "")) assertTrue(Text.of(text).isShown, text)
    }

    @Test
    fun `a text with a character that acts on a terminal or is invisible is not shown`() {
        for (text in listOf("ali\u0007ce", "a\nb", "a\u001b[2J", "a​b", "a­b", "﻿a", "a󠁁", "‮evil")) {
            assertFalse(Text.of(text).isShown, text.map { it.code.toString(16) }.toString())
        }
    }

    @Test
    fun `a text with half of a surrogate pair is not shown`() {
        assertFalse(Text.of("a\uD83D").isShown)
        assertFalse(Text.of("\uDE00a").isShown)
    }

    @Test
    fun `bytes that are no UTF-8 make a text that is not shown`() {
        assertFalse(Text.ofBytes(bytes('a'.code, 0xFF, 'b'.code)).isShown)
        assertFalse(Text.ofBytes(bytes(0xE4, 0xB8)).isShown, "cut off")
    }

    @Test
    fun `a string with the replacement character counts as one that lost a byte`() {
        assertFalse(Text.of("a�b").isShown)
        assertTrue(Text.ofBytes("a�b".encodeToByteArray()).isShown, "the character itself, well formed, was sent")
    }

    @Test
    fun `its length counts a surrogate pair as one character`() {
        assertEquals(3, Text.of("a😀b").length)
        assertEquals(0, Text.of("").length)
        assertEquals(3, Text.ofBytes(bytes('a'.code, 0xFF, 'b'.code)).length, "a lost byte is one replacement character")
    }

    @Test
    fun `its characters are each one character with a pair together`() =
        assertEquals(listOf("a", "😀", "\uD83D", "b"), Text.of("a😀\uD83Db").characters)

    @Test
    fun `what may not be shown is taken out and half a pair with it`() {
        assertEquals("alice", Text.of("al\u0007i\nce").displayable().toString())
        assertEquals("a😀b", Text.of("a😀\uD83Db").displayable().toString())
        assertEquals("a😀", Text.of("a😀\uD83D").displayable().toString(), "a pair cut by length")
        assertEquals("a b", Text.of("a b").displayable().toString())
    }

    @Test
    fun `a character may be shown unless it is a control character or a separator or an override`() {
        assertTrue(Text.isDisplayable('a'))
        assertFalse(Text.isDisplayable('\u0007'))
        assertFalse(Text.isDisplayable('\u009B'))
        assertFalse(Text.isDisplayable(' '))
        assertFalse(Text.isDisplayable('‮'))
    }

    @Test
    fun `two texts with the same bytes are equal`() {
        assertEquals(Text.of("alice"), Text.ofBytes("alice".encodeToByteArray()))
        assertEquals(Text.of("alice").hashCode(), Text.ofBytes("alice".encodeToByteArray()).hashCode())
        assertNotEquals(Text.of("alice"), Text.of("alicE"))
    }

    @Test
    fun `the bytes can't be changed from outside`() {
        val sent = "alice".encodeToByteArray()
        val name = Text.ofBytes(sent)
        sent[0] = 'X'.code.toByte()
        name.toBytes()[1] = 'X'.code.toByte()
        assertContentEquals("alice".encodeToByteArray(), name.toBytes())
    }

    @Test
    fun `as a string a byte that is no UTF-8 becomes the replacement character`() =
        assertEquals("a�b", Text.ofBytes(bytes('a'.code, 0xFF, 'b'.code)).toString())
}
