package io.github.dandidev.sshc.link

import io.github.dandidev.sshc.link.internal.Cipher
import io.github.dandidev.sshc.link.internal.KEY_BYTES
import io.github.dandidev.sshc.link.internal.NONCE_BYTES
import io.github.dandidev.sshc.link.internal.Session
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private val KEY = ByteArray(KEY_BYTES) { it.toByte() }
private val OTHER_KEY = ByteArray(KEY_BYTES) { (it + 1).toByte() }

/** The two ends of a connection: what one seals the other opens, once, in order, and nobody else does. */
class SessionTest {
    private val dialerNumber = ByteArray(NONCE_BYTES) { 1 }
    private val acceptorNumber = ByteArray(NONCE_BYTES) { 2 }
    private val dialer = Session.of(KEY, 1, 2, dialerNumber, acceptorNumber, isDialer = true)
    private val acceptor = Session.of(KEY, 1, 2, dialerNumber, acceptorNumber, isDialer = false)

    private fun text(value: String) = value.encodeToByteArray()

    @Test
    fun `each end opens what the other seals`() {
        assertContentEquals(text("up"), acceptor.openOrNull(dialer.seal(text("up"))))
        assertContentEquals(text("down"), dialer.openOrNull(acceptor.seal(text("down"))))
        assertContentEquals(text("up again"), acceptor.openOrNull(dialer.seal(text("up again"))))
    }

    @Test
    fun `a packet is not opened twice`() {
        val sealed = dialer.seal(text("once"))
        assertNotNull(acceptor.openOrNull(sealed))
        assertNull(acceptor.openOrNull(sealed))
    }

    @Test
    fun `a packet that comes out of order is not opened`() {
        dialer.seal(text("first"))
        assertNull(acceptor.openOrNull(dialer.seal(text("second"))))
    }

    @Test
    fun `a packet sealed for one direction is not opened in the other`() {
        assertNull(dialer.openOrNull(dialer.seal(text("mirror"))))
    }

    @Test
    fun `a packet changed on the way is not opened`() {
        val sealed = dialer.seal(text("intact"))
        sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 1).toByte()
        assertNull(acceptor.openOrNull(sealed))
    }

    @Test
    fun `an end with another key does not open it`() {
        val stranger = Session.of(OTHER_KEY, 1, 2, dialerNumber, acceptorNumber, isDialer = false)
        assertNull(stranger.openOrNull(dialer.seal(text("secret"))))
    }

    @Test
    fun `a packet of another connection is not opened`() {
        val another = Session.of(KEY, 1, 2, dialerNumber, ByteArray(NONCE_BYTES) { 3 }, isDialer = true)
        assertNull(acceptor.openOrNull(another.seal(text("replayed"))))
    }

    @Test
    fun `the numbers drawn make different keys each time`() {
        val first = Session.of(KEY, 1, 2, Cipher.randomBytes(NONCE_BYTES), acceptorNumber, isDialer = true)
        assertNull(acceptor.openOrNull(first.seal(text("new"))))
    }
}
