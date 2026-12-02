package io.github.dandidev.sshc.text

import kotlin.test.Test
import kotlin.test.assertEquals

/** Text that arrives as a byte stream that can be cut anywhere. */
class TextStreamTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `decodes character split across reads`() {
        val d = Text.Stream()
        assertEquals("", d.decode(bytes(0xC3)))
        assertEquals("á", d.decode(bytes(0xA1)))
    }

    @Test
    fun `decodes emoji arriving byte by byte`() {
        val d = Text.Stream()
        val decoded = "😀".encodeToByteArray().joinToString("") { d.decode(byteArrayOf(it)) }
        assertEquals("😀", decoded)
    }

    @Test
    fun `keeps text before an unfinished character`() {
        val d = Text.Stream()
        assertEquals("ab", d.decode(bytes(0x61, 0x62, 0xE4, 0xB8)))
        assertEquals("中c", d.decode(bytes(0xAD, 0x63)))
    }

    @Test
    fun `invalid bytes do not stall`() {
        assertEquals("�a", Text.Stream().decode(bytes(0xFF, 0x61)))
        assertEquals("�a", Text.Stream().decode(bytes(0x80, 0x61)))
        val d = Text.Stream()
        assertEquals("", d.decode(bytes(0xE4)))
        assertEquals("�\r", d.decode(bytes(0x0D)))
    }
}
