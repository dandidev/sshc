package io.github.dandidev.sshc.ssh

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** A user name as bytes: kept as sent, compared by its bytes, and read as text only on request. */
class RawUsernameTest {
    @Test
    fun `two names with the same bytes are equal`() {
        assertEquals(RawUsername("alice".encodeToByteArray()), RawUsername("alice".encodeToByteArray()))
        assertEquals(RawUsername("alice".encodeToByteArray()).hashCode(), RawUsername("alice".encodeToByteArray()).hashCode())
        assertNotEquals(RawUsername("alice".encodeToByteArray()), RawUsername("alicE".encodeToByteArray()))
    }

    @Test
    fun `the bytes can't be changed from outside`() {
        val sent = "alice".encodeToByteArray()
        val name = RawUsername(sent)
        sent[0] = 'X'.code.toByte()
        name.toBytes()[1] = 'X'.code.toByte()
        assertContentEquals("alice".encodeToByteArray(), name.toBytes())
    }

    @Test
    fun `as text a byte that is no UTF-8 becomes the replacement character`() =
        assertEquals("a�b", RawUsername(byteArrayOf('a'.code.toByte(), 0xff.toByte(), 'b'.code.toByte())).toText())
}
