package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals

/** Decoding, width and wrapping of user text. */
class TextTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun decodesCharacterSplitAcrossReads() {
        val d = Utf8Decoder()
        assertEquals("", d.decode(bytes(0xC3)))
        assertEquals("á", d.decode(bytes(0xA1)))
    }

    @Test
    fun decodesEmojiArrivingByteByByte() {
        val d = Utf8Decoder()
        val decoded = "😀".encodeToByteArray().joinToString("") { d.decode(byteArrayOf(it)) }
        assertEquals("😀", decoded)
    }

    @Test
    fun keepsTextBeforeAnUnfinishedCharacter() {
        val d = Utf8Decoder()
        assertEquals("ab", d.decode(bytes(0x61, 0x62, 0xE4, 0xB8)))
        assertEquals("中c", d.decode(bytes(0xAD, 0x63)))
    }

    @Test
    fun invalidBytesDoNotStall() {
        assertEquals("�a", Utf8Decoder().decode(bytes(0xFF, 0x61)))
        assertEquals("�a", Utf8Decoder().decode(bytes(0x80, 0x61)))
        val d = Utf8Decoder()
        assertEquals("", d.decode(bytes(0xE4)))
        assertEquals("�\r", d.decode(bytes(0x0D)))
    }

    @Test
    fun charSizeKeepsPairsTogether() {
        assertEquals(2, "😀".charSizeAt(0))
        assertEquals(1, "á".charSizeAt(0))
        assertEquals(1, "\uD83D".charSizeAt(0))
    }

    @Test
    fun deletesWholeLastCharacter() {
        val sb = StringBuilder("a😀")
        sb.deleteLastChar()
        assertEquals("a", sb.toString())
        sb.deleteLastChar()
        sb.deleteLastChar() // empty: nothing happens
        assertEquals("", sb.toString())
    }

    @Test
    fun measuresDisplayWidth() {
        assertEquals(5, displayWidth("hello"))
        assertEquals(3, displayWidth("árv"))
        assertEquals(4, displayWidth("中文"))
        assertEquals(2, displayWidth("😀"))
        assertEquals(1, displayWidth("é")) // e + combining accent
        assertEquals(0, displayWidth(""))
    }

    @Test
    fun countsRowsAboveCursor() {
        assertEquals(0, rowsAboveCursor(0, 80))
        assertEquals(0, rowsAboveCursor(79, 80))
        assertEquals(0, rowsAboveCursor(80, 80)) // full row, wrap still pending
        assertEquals(1, rowsAboveCursor(81, 80))
        assertEquals(2, rowsAboveCursor(161, 80))
        assertEquals(4, rowsAboveCursor(5, 1))
    }

    @Test
    fun unknownColumnsFallBackToDefault() {
        assertEquals(DEFAULT_TERMINAL_COLUMNS, usableColumns(0))
        assertEquals(DEFAULT_TERMINAL_COLUMNS, usableColumns(-5))
        assertEquals(120, usableColumns(120))
    }
}
