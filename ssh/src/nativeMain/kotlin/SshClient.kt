package io.github.dandidev.sshc.ssh

/** Most unsent output kept for a client that isn't reading, before it counts as an [ClientOverflow.OUTPUT]. */
public const val MAX_UNSENT_BYTES: Int = 256 * 1024

/**
 * A client that has logged in: who it is, what it sends, and the way to send it output and to end it.
 *
 * It's what the server hands over once a login is done, so the program never sees SSH: the client's window,
 * the order in which libssh reports input, and how a quit ends a connection all stay behind it. The program
 * owns it from then on and must [close] it, which also tells the server that the connection no longer
 * counts. Reactor thread only.
 */
public interface SshClient {
    /** The client's numeric address, or "unknown", which the limits count as one source. */
    public val clientIp: String

    /** The SSH user name the client logged in with, as it sent it. */
    public val username: String

    /** The fingerprint of the key the client proved, "SHA256:...". */
    public val fingerprint: String

    /**
     * From now on, runs [onInput] when the client has something new for [takeInput], or the connection has
     * ended. It runs inside libssh's poll, so it must only signal. If something arrived before this call, it
     * runs at once. Call it once.
     */
    public fun listen(onInput: () -> Unit)

    /** Takes everything the client sent since the last call, and whether its input ended after it. */
    public fun takeInput(): ClientInput

    /** Adds [bytes] to the output. It never sends: sending runs libssh's poll, see [send]. */
    public fun enqueue(bytes: ByteArray)

    /**
     * Sends as much of the output as the client's window takes, and keeps the rest for a later call. Call it
     * outside the handling of input, as it can run libssh's poll. After [quit], it sends nothing.
     */
    public fun send()

    /** Which of the client's stores is full, if one is: the program should end such a client. */
    public val overflow: ClientOverflow?

    /**
     * Whether the connection is over: the socket was lost, the client ended the channel, sending failed,
     * or a [quit] is done. Once true, it stays true.
     */
    public val hasEnded: Boolean

    /**
     * Ends the connection the way the client expects: tells it the [exitStatus], that nothing more comes,
     * and asks it to close. The client gets a short time to do so before [hasEnded] turns true anyway.
     */
    public fun quit(exitStatus: Int)

    /**
     * Sends what fits of the output, and the [exitStatus] if there is one, then frees everything the
     * connection holds. Nothing may be called after it.
     */
    public fun close(exitStatus: Int? = null)
}

/** What a client sent since it was last asked: its [bytes] in order, and whether its input [hasEnded] after them. */
public class ClientInput(public val bytes: List<ByteArray>, public val hasEnded: Boolean)

/** A client's store that ran full. */
public enum class ClientOverflow {
    /** The client sent more than the program took in time. What didn't fit is lost. */
    INPUT,

    /** The client left more than [MAX_UNSENT_BYTES] of its output unread. */
    OUTPUT,
}
