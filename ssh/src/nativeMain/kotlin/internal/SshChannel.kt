package io.github.dandidev.sshc.ssh.internal

/** A client's channel without libssh, so tests can fake it; its session frees it. */
internal interface SshChannel {
    val hasInputEnded: Boolean

    /** Call it once. */
    fun listen(events: SshChannelEvents)

    /** Bytes that didn't go to the listener, such as those sent before [listen]. */
    fun readWaitingOrNull(): ByteArray?

    /** Returns how many fit the window, maybe 0, or null if the channel failed; [bytes] must not be empty. */
    fun sendSomeOrNull(bytes: ByteArray): Int?

    /** The exit status of the client's shell. */
    fun sendExitStatus(status: Int)

    /** Nothing more comes from the server. */
    fun sendEof()

    /** Asks the client to close the channel. */
    fun sendClose()
}

/** Called inside libssh's poll, so it only stores and signals: sending would run the poll within itself. */
internal interface SshChannelEvents {
    /** Only stores [bytes]; the reactor handles them later. */
    fun store(bytes: ByteArray)

    /** As with Ctrl-D. */
    fun handleInputEnd()

    /** The client ended the channel. */
    fun handleChannelEnd()
}
