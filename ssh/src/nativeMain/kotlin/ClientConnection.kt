package io.github.dandidev.sshc.ssh

/** Most queued output kept for a client that isn't reading, before its [Buffer.OUTPUT] counts as overflowed. */
public const val MAX_QUEUED_OUTPUT_BYTES: Int = 256 * 1024

/**
 * The connection of a client that has logged in, so that the program never sees SSH: the window, libssh's input
 * order and the steps of a graceful close stay behind it. The program must [closeNow] it. Reactor thread only.
 */
public interface ClientConnection {
    /** The client's numeric address and port, `ip:port`, or "unknown". */
    public val clientAddress: String

    /** The SSH username, as the client sent it, untrusted. */
    public val sshUsername: RawUsername

    /** The fingerprint of the key the client proved, "SHA256:...". */
    public val keyFingerprint: String

    /**
     * Runs [onActivity] whenever there's something new for [takeReceived], at once if something came before. It runs
     * inside libssh's poll, so it must only signal. Call it once.
     */
    public fun notifyOnActivity(onActivity: () -> Unit)

    /** Takes everything the client sent since the last call, and whether its input ended after it. */
    public fun takeReceived(): Received

    /** Adds [bytes] to the output without sending, as sending runs libssh's poll; see [flush]. */
    public fun queue(bytes: ByteArray)

    /** Sends what the client's window takes of the queued output; call it outside input handling, as it can run libssh's poll. */
    public fun flush()

    /** The buffer that ran full, or null if none did; the program should end such a client. */
    public val overflowedBuffer: Buffer?

    /** Whether the connection is over: lost socket, ended channel, failed send or finished [closeGracefully]. Stays true. */
    public val isDisconnected: Boolean

    /** libssh's explanation of the connection's last error, such as a socket that disconnected, or null if it has none. */
    public val disconnectReason: String?

    /**
     * Ends the connection the way the client expects: exit status, EOF, close. The client gets a short time
     * before [isDisconnected] turns true anyway.
     */
    public fun closeGracefully(exitStatus: Int)

    /** Sends what fits and the [exitStatus], then frees everything; nothing may be called after it. */
    public fun closeNow(exitStatus: Int? = null)
}

/** What a client sent since it was last asked; [isEndOfInput] means after all the [chunks]. */
public class Received(public val chunks: List<ByteArray>, public val isEndOfInput: Boolean)

/** A client's buffer, in or out. */
public enum class Buffer {
    /** What the client sent and the program has not taken yet. What didn't fit is lost. */
    INPUT,

    /** What waits to be sent; it overflows past [MAX_QUEUED_OUTPUT_BYTES] unread. */
    OUTPUT,
}
