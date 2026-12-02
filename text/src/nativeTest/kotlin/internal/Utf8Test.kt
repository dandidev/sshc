package io.github.dandidev.sshc.text.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which bytes are UTF-8, and what becomes of the rest. */
class Utf8Test {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun lengthOf(vararg values: Int) = Utf8.sequenceLengthAt(bytes(*values), 0)

    @Test
    fun `a well formed sequence has the length of its character`() {
        for ((character, length) in listOf("a" to 1, "á" to 2, "中" to 3, "😀" to 4)) {
            assertEquals(length, Utf8.sequenceLengthAt(character.encodeToByteArray(), 0), character)
        }
    }

    @Test
    fun `the first and the last sequence of each narrowed range are well formed`() {
        assertEquals(3, lengthOf(0xE0, 0xA0, 0x80), "the first of three bytes")
        assertEquals(3, lengthOf(0xED, 0x9F, 0xBF), "the last before the surrogates")
        assertEquals(4, lengthOf(0xF0, 0x90, 0x80, 0x80), "the first of four bytes")
        assertEquals(4, lengthOf(0xF4, 0x8F, 0xBF, 0xBF), "the last code point")
    }

    @Test
    fun `a sequence starts where it is asked for`() = assertEquals(2, Utf8.sequenceLengthAt("aá".encodeToByteArray(), 1))

    @Test
    fun `a byte that can start no sequence has no length`() {
        for (lead in listOf(0x80, 0xBF, 0xC0, 0xC1, 0xF5, 0xFF)) assertEquals(0, lengthOf(lead, 0x80, 0x80, 0x80), "$lead")
    }

    @Test
    fun `an overlong form or a surrogate or a code point above the last is no sequence`() {
        assertEquals(0, lengthOf(0xE0, 0x9F, 0x80), "overlong in three bytes")
        assertEquals(0, lengthOf(0xED, 0xA0, 0x80), "a surrogate")
        assertEquals(0, lengthOf(0xF0, 0x8F, 0x80, 0x80), "overlong in four bytes")
        assertEquals(0, lengthOf(0xF4, 0x90, 0x80, 0x80), "above U+10FFFF")
    }

    @Test
    fun `a sequence that is cut off or broken in its middle is none`() {
        assertEquals(0, lengthOf(0xE4, 0xB8), "cut off")
        assertEquals(0, lengthOf(0xC3, 0x41), "no continuation second")
        assertEquals(0, lengthOf(0xE4, 0xB8, 0x41), "no continuation third")
        assertEquals(0, lengthOf(0xF0, 0x90, 0x80, 0x41), "no continuation fourth")
    }

    @Test
    fun `a byte that is not UTF-8 is decoded as a mark that something may be lost`() {
        val text = Utf8.decode(bytes(0x61, 0xFF, 0x62))
        assertEquals("a�b", text)
        assertTrue(Utf8.isLossy(text))
    }

    @Test
    fun `well formed text is decoded without loss`() {
        val text = Utf8.decode("Őry 中 😀".encodeToByteArray())
        assertEquals("Őry 中 😀", text)
        assertFalse(Utf8.isLossy(text))
    }

    @Test
    fun `bytes are well formed when every byte is part of a well formed sequence`() {
        assertTrue(Utf8.isWellFormed("a中😀".encodeToByteArray()))
        assertTrue(Utf8.isWellFormed(ByteArray(0)))
        assertFalse(Utf8.isWellFormed(bytes('a'.code, 0xFF)), "a byte no sequence uses")
        assertFalse(Utf8.isWellFormed(bytes(0xE4, 0xB8)), "cut off at the end")
        assertFalse(Utf8.isWellFormed(bytes('a'.code, 0x80)), "a continuation alone")
    }
}
