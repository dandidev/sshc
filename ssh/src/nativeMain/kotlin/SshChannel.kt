package io.github.dandidev.sshc.ssh

/**
 * The channel a client chats on, as the program sees it once the client has logged in.
 *
 * It exists so that the program's logic never touches libssh, and tests can put a fake in its place. It only
 * reads and sends: the channel belongs to its [SshClient], which frees it.
 */
public interface SshChannel {
    /** Whether the client has said it won't send anything more. */
    public val hasInputEnded: Boolean

    /** From now on, tells [events] what happens on the channel. Call it once. */
    public fun listen(events: SshChannelEvents)

    /** What has arrived without going to the listener, such as bytes sent before [listen], or null if nothing has. */
    public fun readWaitingOrNull(): ByteArray?

    /**
     * Sends as much of [bytes] as the client's window takes, and returns how many that was, which can be 0.
     * Null means the channel has failed. [bytes] must not be empty.
     */
    public fun sendSomeOrNull(bytes: ByteArray): Int?

    /** Tells the client the exit [status] of its shell. */
    public fun sendExitStatus(status: Int)

    /** Tells the client the server won't send anything more. */
    public fun sendEof()

    /** Asks the client to close the channel. */
    public fun sendClose()
}

/**
 * What a [SshChannel] reports while the reactor waits.
 *
 * It's called from inside libssh's poll, so an implementation only stores and signals, and never sends:
 * sending would run the poll again from within itself.
 */
public interface SshChannelEvents {
    /** The client sent [bytes]. */
    public fun store(bytes: ByteArray)

    /** The client won't send anything more, as with Ctrl-D. */
    public fun handleInputEnd()

    /** The client ended the channel. */
    public fun handleChannelEnd()
}
