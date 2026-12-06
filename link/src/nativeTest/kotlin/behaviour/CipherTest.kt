package io.github.dandidev.sshc.link.behaviour

import io.github.dandidev.sshc.link.internal.Cipher
import io.github.dandidev.sshc.link.internal.KEY_BYTES
import io.github.dandidev.sshc.link.internal.MAC_BYTES
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private fun key(seed: Int) = ByteArray(KEY_BYTES) { (it + seed).toByte() }

/** What the module assumes of libsodium: sealing, opening, making keys and drawing numbers. */
class CipherTest {
    @Test
    fun `what is sealed is opened with the same key and count`() {
        val sealed = Cipher.seal(key(1), 7, "hello".encodeToByteArray())
        assertEquals(5 + MAC_BYTES, sealed.size)
        assertContentEquals("hello".encodeToByteArray(), Cipher.openOrNull(key(1), 7, sealed))
    }

    @Test
    fun `nothing is a packet that is sealed and opened`() {
        val sealed = Cipher.seal(key(1), 0, ByteArray(0))
        assertEquals(MAC_BYTES, sealed.size)
        assertContentEquals(ByteArray(0), Cipher.openOrNull(key(1), 0, sealed))
    }

    @Test
    fun `another key or another count does not open it`() {
        val sealed = Cipher.seal(key(1), 3, "x".encodeToByteArray())
        assertNull(Cipher.openOrNull(key(2), 3, sealed))
        assertNull(Cipher.openOrNull(key(1), 4, sealed))
    }

    @Test
    fun `a packet that was changed in any byte is not opened`() {
        val sealed = Cipher.seal(key(1), 0, "some text".encodeToByteArray())
        for (i in sealed.indices) {
            val changed = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull(Cipher.openOrNull(key(1), 0, changed), "byte $i")
        }
    }

    @Test
    fun `less than a tag is not opened`() {
        assertNull(Cipher.openOrNull(key(1), 0, ByteArray(MAC_BYTES - 1)))
    }

    @Test
    fun `a derived key is the same for the same key and context and differs for another`() {
        val context = "context".encodeToByteArray()
        assertEquals(KEY_BYTES, Cipher.deriveKey(key(1), context).size)
        assertContentEquals(Cipher.deriveKey(key(1), context), Cipher.deriveKey(key(1), context))
        assertFalse(Cipher.deriveKey(key(1), context).contentEquals(Cipher.deriveKey(key(2), context)))
        assertFalse(Cipher.deriveKey(key(1), context).contentEquals(Cipher.deriveKey(key(1), "other".encodeToByteArray())))
    }

    @Test
    fun `random bytes have the length asked and differ from call to call`() {
        assertEquals(24, Cipher.randomBytes(24).size)
        assertFalse(Cipher.randomBytes(24).contentEquals(Cipher.randomBytes(24)))
        assertEquals(0, Cipher.randomBytes(0).size)
    }

    @Test
    fun `a wiped key is zeros`() {
        val bytes = key(5)
        Cipher.wipe(bytes)
        assertNotNull(bytes)
        assertContentEquals(ByteArray(KEY_BYTES), bytes)
    }
}
