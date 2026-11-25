package io.github.dandidev.sshc.ssh.internal

/** The channel a client chats on, without libssh, so that tests can fake it; its session frees it. */
internal interface SshChannel {
    val isEof: Boolean

    /** Reports what happens on the channel to [events] from now on; call it once. */
    fun setListener(listener: ChannelListener)

    /** Reads bytes that didn't go to the listener, such as those sent before [setListener], or returns null. */
    fun readAvailableOrNull(): ByteArray?

    /**
     * Sends what fits the window and returns how much, maybe 0, or null if the channel failed. [bytes] must not be
     * empty.
     */
    fun writeSomeOrNull(bytes: ByteArray): Int?

    /** Tells the client the exit [status] of its shell. */
    fun sendExitStatus(status: Int)

    /** Tells the client that nothing more comes from the server. */
    fun sendEof()

    /** Asks the client to close the channel. */
    fun sendClose()
}

/**
 * The listener of a [SshChannel], called inside libssh's poll, so it only stores and signals: sending would run
 * the poll within itself.
 */
internal interface ChannelListener {
    /** Stores [bytes] the client sent; the reactor handles them later. */
    fun onData(bytes: ByteArray)

    /** Reports that the client won't send anything more, as with Ctrl-D. */
    fun onEof()

    /** Reports that the client ended the channel. */
    fun onChannelClose()

    /** Reports that the client's window has room again, so output that waited can go. */
    fun onWindowOpen()
}
