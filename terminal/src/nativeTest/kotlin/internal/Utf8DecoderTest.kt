package io.github.dandidev.sshc.terminal.internal

import kotlin.test.Test
import kotlin.test.assertEquals

/** Decoding a byte stream that can be cut anywhere. */
class Utf8DecoderTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `decodes character split across reads`() {
        val d = Utf8Decoder()
        assertEquals("", d.decode(bytes(0xC3)))
        assertEquals("á", d.decode(bytes(0xA1)))
    }

    @Test
    fun `decodes emoji arriving byte by byte`() {
        val d = Utf8Decoder()
        val decoded = "😀".encodeToByteArray().joinToString("") { d.decode(byteArrayOf(it)) }
        assertEquals("😀", decoded)
    }

    @Test
    fun `keeps text before an unfinished character`() {
        val d = Utf8Decoder()
        assertEquals("ab", d.decode(bytes(0x61, 0x62, 0xE4, 0xB8)))
        assertEquals("中c", d.decode(bytes(0xAD, 0x63)))
    }

    @Test
    fun `invalid bytes do not stall`() {
        assertEquals("�a", Utf8Decoder().decode(bytes(0xFF, 0x61)))
        assertEquals("�a", Utf8Decoder().decode(bytes(0x80, 0x61)))
        val d = Utf8Decoder()
        assertEquals("", d.decode(bytes(0xE4)))
        assertEquals("�\r", d.decode(bytes(0x0D)))
    }
}
