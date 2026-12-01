package io.github.dandidev.sshc.text

import kotlin.test.Test
import kotlin.test.assertEquals

/** What a text a client chose looks like once it is escaped: what shows stays, every other byte is written out. */
class RawTextEscapingTest {
    // What a client that sent [bytes] is shown, with a quote that can't be ended.
    private fun escaped(bytes: ByteArray): String = RawText(bytes).escaped(delimiter = '\'')

    private fun escaped(text: String): String = escaped(text.encodeToByteArray())

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `signs that show stay as they are`() =
        assertEquals("a;b,c._d@e-f+g!h#i/j:k=l?m[n]o{p}q~r\\x27\"", escaped("a;b,c._d@e-f+g!h#i/j:k=l?m[n]o{p}q~r'\""))

    @Test
    fun `a space stays`() = assertEquals("John Smith", escaped("John Smith"))

    @Test
    fun `letters of any script stay`() {
        for (name in listOf("éva", "Ölçü", "张伟", "Δημήτρης", "аlice", "שלום")) assertEquals(name, escaped(name))
    }

    @Test
    fun `a combining accent and an emoji stay`() {
        assertEquals("é", escaped("é"))
        assertEquals("👍", escaped("👍"))
    }

    @Test
    fun `control characters are escaped byte by byte`() {
        assertEquals("\\x00\\x07\\x08\\x09\\x0a\\x0d\\x7f", escaped("\u0000\u0007\b\t\n\r\u007f"))
        assertEquals("\\x1b[2Jevil", escaped("\u001b[2Jevil"))
    }

    @Test
    fun `C1 control characters are escaped as their two bytes`() {
        assertEquals("\\xc2\\x85", escaped("\u0085"))
        assertEquals("\\xc2\\x9b31m", escaped("\u009b31m"))
    }

    @Test
    fun `invisible characters are escaped`() {
        assertEquals("a\\xe2\\x80\\x8bb", escaped("a​b"), "zero-width space")
        assertEquals("a\\xc2\\xadb", escaped("a­b"), "soft hyphen")
        assertEquals("\\xef\\xbb\\xbfa", escaped("﻿a"), "byte order mark")
        assertEquals("a\\xe2\\x80\\x8e", escaped("a‎"), "left-to-right mark")
        assertEquals("👨\\xe2\\x80\\x8d👩", escaped("👨‍👩"), "zero-width joiner")
    }

    @Test
    fun `an invisible character above U+FFFF is escaped as its four bytes`() =
        assertEquals("a\\xf3\\xa0\\x81\\x81", escaped("a\uDB40\uDC41"), "the tag character U+E0041")

    @Test
    fun `direction overrides and line separators are escaped`() {
        assertEquals("\\xe2\\x80\\xaeevil", escaped("‮evil"), "right-to-left override")
        assertEquals("\\xe2\\x81\\xa6a", escaped("⁦a"), "left-to-right isolate")
        assertEquals("a\\xe2\\x80\\xa8b", escaped("a b"), "line separator")
    }

    @Test
    fun `the escape character is escaped so that an escape can't be faked`() =
        assertEquals("\\x5cx07", escaped("\\x07"))

    @Test
    fun `bytes that are no UTF-8 are escaped one by one`() {
        assertEquals("a\\xffb", escaped(bytes('a'.code, 0xff, 'b'.code)), "a byte UTF-8 never uses")
        assertEquals("\\x80", escaped(bytes(0x80)), "a continuation byte alone")
        assertEquals("a\\xe2\\x82", escaped(bytes('a'.code, 0xe2, 0x82)), "a sequence cut off at the end")
        assertEquals("\\xe2\\x82a", escaped(bytes(0xe2, 0x82, 'a'.code)), "a sequence cut off by a letter")
    }

    @Test
    fun `forms that UTF-8 forbids are escaped`() {
        assertEquals("\\xc0\\xaf", escaped(bytes(0xc0, 0xaf)), "an overlong slash")
        assertEquals("\\xe0\\x80\\xaf", escaped(bytes(0xe0, 0x80, 0xaf)), "an overlong slash in three bytes")
        assertEquals("\\xed\\xa0\\x80", escaped(bytes(0xed, 0xa0, 0x80)), "a surrogate")
        assertEquals("\\xf4\\x90\\x80\\x80", escaped(bytes(0xf4, 0x90, 0x80, 0x80)), "above U+10FFFF")
    }

    @Test
    fun `without a delimiter a quote stays as it is`() = assertEquals("it's", RawText("it's".encodeToByteArray()).escaped())

    @Test
    fun `the delimiter given is the one escaped`() =
        assertEquals("a\\x22b'c", RawText("a\"b'c".encodeToByteArray()).escaped(delimiter = '"'))
}
