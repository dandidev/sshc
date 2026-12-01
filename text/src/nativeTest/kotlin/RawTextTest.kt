package io.github.dandidev.sshc.text

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Text as bytes: kept as it came, compared by its bytes, and read as text only on request. */
class RawTextTest {
    @Test
    fun `two names with the same bytes are equal`() {
        assertEquals(RawText("alice".encodeToByteArray()), RawText("alice".encodeToByteArray()))
        assertEquals(RawText("alice".encodeToByteArray()).hashCode(), RawText("alice".encodeToByteArray()).hashCode())
        assertNotEquals(RawText("alice".encodeToByteArray()), RawText("alicE".encodeToByteArray()))
    }

    @Test
    fun `the bytes can't be changed from outside`() {
        val sent = "alice".encodeToByteArray()
        val name = RawText(sent)
        sent[0] = 'X'.code.toByte()
        name.toBytes()[1] = 'X'.code.toByte()
        assertContentEquals("alice".encodeToByteArray(), name.toBytes())
    }

    @Test
    fun `as text a byte that is no UTF-8 becomes the replacement character`() =
        assertEquals("a�b", RawText(byteArrayOf('a'.code.toByte(), 0xff.toByte(), 'b'.code.toByte())).toText())
}
