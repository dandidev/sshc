package io.github.dandidev.sshc.log

import io.github.dandidev.sshc.log.Log.quoted
import io.github.dandidev.sshc.text.Text
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a value a client chose looks like in a line. */
class QuotingTest {
    @Test
    fun `a value is put between quotes`() = assertEquals("'John Smith'", quoted("John Smith"))

    @Test
    fun `a quote in a value cannot end the quotes`() =
        assertEquals("'x\\x27 changed to \\x27admin'", quoted("x' changed to 'admin"))

    @Test
    fun `bytes a client sent are quoted without losing one`() {
        assertEquals("'a\\xffb'", quoted(Text.ofBytes(byteArrayOf('a'.code.toByte(), 0xff.toByte(), 'b'.code.toByte()))))
        assertEquals("'\\x1b[2Jevil'", quoted(Text.of("\u001b[2Jevil")))
    }

    @Test
    fun `an empty value is two quotes`() = assertEquals("''", quoted(Text.ofBytes(ByteArray(0))))
}
