package io.github.dandidev.sshc.log

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant

/** The line of each level, and what a value a client chose looks like in one. */
class LogTest {
    // The log is the process's own, so what an earlier test left in it goes first.
    @BeforeTest
    fun emptyTheLog() {
        Log.takeQueued()
    }

    // The one line [log] queued, without its time, which has to be the time of the call.
    private fun logged(log: () -> Unit): String {
        val before = Clock.System.now()
        log()
        val line = Log.takeQueued().single()
        val time = Instant.parse(line.substringBefore(' '))
        assertEquals(true, time in before..Clock.System.now(), line)
        return line.substringAfter(' ')
    }

    @Test
    fun `a line is the time the level and the text`() =
        assertEquals("INFO Server stopped.", logged { Log.info("Server stopped.") })

    @Test
    fun `an error is logged with its level`() =
        assertEquals("ERROR Accept error: x", logged { Log.error("Accept error: x") })

    @Test
    fun `a text cannot start another line or act on a terminal`() =
        assertEquals("INFO a[2Jbc", logged { Log.info("a\u001b[2J\u0007b\r\nc") })

    @Test
    fun `a value is put between quotes`() = assertEquals("'John Smith'", Log.quoted("John Smith"))

    @Test
    fun `a quote in a value cannot end the quotes`() =
        assertEquals("'x\\x27 changed to \\x27admin'", Log.quoted("x' changed to 'admin"))

    // What stands between the quotes for a client that sent [bytes].
    private fun inQuotes(bytes: ByteArray): String = Log.quoted(bytes).removeSurrounding("'")

    private fun inQuotes(text: String): String = inQuotes(text.encodeToByteArray())

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `signs that show stay as they are`() =
        assertEquals("a;b,c._d@e-f+g!h#i/j:k=l?m[n]o{p}q~r\\x27\"", inQuotes("a;b,c._d@e-f+g!h#i/j:k=l?m[n]o{p}q~r'\""))

    @Test
    fun `a space stays`() = assertEquals("John Smith", inQuotes("John Smith"))

    @Test
    fun `letters of any script stay`() {
        for (name in listOf("éva", "Ölçü", "张伟", "Δημήτρης", "аlice", "שלום")) assertEquals(name, inQuotes(name))
    }

    @Test
    fun `a combining accent and an emoji stay`() {
        assertEquals("é", inQuotes("é"))
        assertEquals("👍", inQuotes("👍"))
    }

    @Test
    fun `control characters are escaped byte by byte`() {
        assertEquals("\\x00\\x07\\x08\\x09\\x0a\\x0d\\x7f", inQuotes("\u0000\u0007\b\t\n\r\u007f"))
        assertEquals("\\x1b[2Jevil", inQuotes("\u001b[2Jevil"))
    }

    @Test
    fun `C1 control characters are escaped as their two bytes`() {
        assertEquals("\\xc2\\x85", inQuotes("\u0085"))
        assertEquals("\\xc2\\x9b31m", inQuotes("\u009b31m"))
    }

    @Test
    fun `invisible characters are escaped`() {
        assertEquals("a\\xe2\\x80\\x8bb", inQuotes("a​b"), "zero-width space")
        assertEquals("a\\xc2\\xadb", inQuotes("a­b"), "soft hyphen")
        assertEquals("\\xef\\xbb\\xbfa", inQuotes("﻿a"), "byte order mark")
        assertEquals("a\\xe2\\x80\\x8e", inQuotes("a‎"), "left-to-right mark")
        assertEquals("👨\\xe2\\x80\\x8d👩", inQuotes("👨‍👩"), "zero-width joiner")
    }

    @Test
    fun `an invisible character above U+FFFF is escaped as its four bytes`() =
        assertEquals("a\\xf3\\xa0\\x81\\x81", inQuotes("a\uDB40\uDC41"), "the tag character U+E0041")

    @Test
    fun `direction overrides and line separators are escaped`() {
        assertEquals("\\xe2\\x80\\xaeevil", inQuotes("‮evil"), "right-to-left override")
        assertEquals("\\xe2\\x81\\xa6a", inQuotes("⁦a"), "left-to-right isolate")
        assertEquals("a\\xe2\\x80\\xa8b", inQuotes("a b"), "line separator")
    }

    @Test
    fun `the escape character is escaped so that an escape can't be faked`() =
        assertEquals("\\x5cx07", inQuotes("\\x07"))

    @Test
    fun `bytes that are no UTF-8 are escaped one by one`() {
        assertEquals("a\\xffb", inQuotes(bytes('a'.code, 0xff, 'b'.code)), "a byte UTF-8 never uses")
        assertEquals("\\x80", inQuotes(bytes(0x80)), "a continuation byte alone")
        assertEquals("a\\xe2\\x82", inQuotes(bytes('a'.code, 0xe2, 0x82)), "a sequence cut off at the end")
        assertEquals("\\xe2\\x82a", inQuotes(bytes(0xe2, 0x82, 'a'.code)), "a sequence cut off by a letter")
    }

    @Test
    fun `forms that UTF-8 forbids are escaped`() {
        assertEquals("\\xc0\\xaf", inQuotes(bytes(0xc0, 0xaf)), "an overlong slash")
        assertEquals("\\xe0\\x80\\xaf", inQuotes(bytes(0xe0, 0x80, 0xaf)), "an overlong slash in three bytes")
        assertEquals("\\xed\\xa0\\x80", inQuotes(bytes(0xed, 0xa0, 0x80)), "a surrogate")
        assertEquals("\\xf4\\x90\\x80\\x80", inQuotes(bytes(0xf4, 0x90, 0x80, 0x80)), "above U+10FFFF")
    }

    @Test
    fun `an empty value is two quotes`() = assertEquals("''", Log.quoted(ByteArray(0)))
}
