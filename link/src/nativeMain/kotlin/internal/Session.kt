package io.github.dandidev.sshc.link.internal

private const val CONTEXT = "sshc-link-v1"
private const val FROM_DIALER = 'D'.code.toByte()
private const val FROM_ACCEPTOR = 'A'.code.toByte()

/**
 * The keys of one connection, one for each direction, made from the cluster's key and the numbers both ends drew, so
 * that nothing sealed on one connection is any good on another; and the count of the packets so far each way, which
 * the sealing uses once each, so that a packet that is replayed, dropped or moved is not opened.
 */
internal class Session private constructor(private val sendKey: ByteArray, private val receiveKey: ByteArray) {
    private var sent = 0L
    private var received = 0L

    /** Returns [plain] sealed as the next packet this way. */
    fun seal(plain: ByteArray): ByteArray = Cipher.seal(sendKey, sent++, plain)

    /** Returns what [sealed] holds if it is the next packet from the other end, else null, and then the session is no good. */
    fun openOrNull(sealed: ByteArray): ByteArray? = Cipher.openOrNull(receiveKey, received, sealed)?.also { received++ }

    /** Returns the packet that proves the key to the other end: the next one this way, sealed, holding nothing. */
    fun proof(): ByteArray = seal(ByteArray(0))

    /** Returns whether [sealed] is the other end's proof: its next packet, holding nothing; if not, the session is no good. */
    fun isProof(sealed: ByteArray): Boolean = openOrNull(sealed)?.isEmpty() == true

    /** Overwrites the keys. */
    fun wipe() {
        Cipher.wipe(sendKey)
        Cipher.wipe(receiveKey)
    }

    companion object {
        /**
         * Returns the session of the connection that node [dialer] made to node [acceptor], each having drawn its
         * number, as seen from the dialer if [isDialer], else from the acceptor.
         */
        fun of(clusterKey: ByteArray, dialer: Long, acceptor: Long, dialerNonce: ByteArray, acceptorNonce: ByteArray, isDialer: Boolean): Session {
            fun key(direction: Byte) = Cipher.deriveKey(
                clusterKey,
                CONTEXT.encodeToByteArray() + direction + dialer.toBytes() + acceptor.toBytes() + dialerNonce + acceptorNonce,
            )
            val fromDialer = key(FROM_DIALER)
            val fromAcceptor = key(FROM_ACCEPTOR)
            return if (isDialer) Session(fromDialer, fromAcceptor) else Session(fromAcceptor, fromDialer)
        }

        private fun Long.toBytes() = ByteArray(Long.SIZE_BYTES) { i -> (this shr (i * 8)).toByte() }
    }
}
