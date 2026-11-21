package io.github.dandidev.sshc.ssh

/** Most unsent output kept for a client that isn't reading, before it counts as an [ClientOverflow.OUTPUT]. */
public const val MAX_UNSENT_BYTES: Int = 256 * 1024

/**
 * A client that has logged in, so that the program never sees SSH: the window, libssh's input order and a quit's
 * steps stay behind it. The program must [close] it. Reactor thread only.
 */
public interface SshClient {
    /** The client's numeric address, or "unknown". */
    public val clientIp: String

    /** The SSH username, as the client sent it, untrusted. */
    public val username: String

    /** The fingerprint of the key the client proved, "SHA256:...". */
    public val fingerprint: String

    /**
     * Runs [onActivity] whenever there's something new for [takeInput], at once if something came before. It runs
     * inside libssh's poll, so it must only signal. Call it once.
     */
    public fun listen(onActivity: () -> Unit)

    /** Takes everything the client sent since the last call, and whether its input ended after it. */
    public fun takeInput(): ClientInput

    /** Adds [bytes] to the output without sending, as sending runs libssh's poll; see [send]. */
    public fun enqueue(bytes: ByteArray)

    /** Sends what the client's window takes; call it outside input handling, as it can run libssh's poll. */
    public fun send()

    /** The store that ran full, if any; the program should end such a client. */
    public val overflow: ClientOverflow?

    /** Whether the connection is over: lost socket, ended channel, failed send or finished [quit]. Stays true. */
    public val hasEnded: Boolean

    /** libssh's explanation of the connection's last error, such as a socket that disconnected, or null if it has none. */
    public val endError: String?

    /**
     * Ends the connection the way the client expects: exit status, EOF, close. The client gets a short time
     * before [hasEnded] turns true anyway.
     */
    public fun quit(exitStatus: Int)

    /** Sends what fits and the [exitStatus], then frees everything; nothing may be called after it. */
    public fun close(exitStatus: Int? = null)
}

/** What a client sent since it was last asked; [hasEnded] means after all the [bytes]. */
public class ClientInput(public val bytes: List<ByteArray>, public val hasEnded: Boolean)

/** A client's store that ran full. */
public enum class ClientOverflow {
    /** The client sent more than the program took in time. What didn't fit is lost. */
    INPUT,

    /** The client left more than [MAX_UNSENT_BYTES] of its output unread. */
    OUTPUT,
}
