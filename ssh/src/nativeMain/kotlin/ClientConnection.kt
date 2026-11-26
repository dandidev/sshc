package io.github.dandidev.sshc.ssh

/** Most queued output kept for a client that isn't reading, before its [Buffer.OUTPUT] counts as overflowed. */
public const val MAX_QUEUED_OUTPUT_BYTES: Int = 256 * 1024

/**
 * The connection of a client that has logged in, so that the program never sees SSH: what happens to it comes as
 * [SshEvent]s from [SshServer.awaitEvents], and the window, libssh's input order, when output may be sent and the
 * steps of a graceful close stay behind it. The program must [closeNow] it. Reactor thread only.
 */
public interface ClientConnection {
    /** The client's numeric address and port, `ip:port`, or "unknown". */
    public val clientAddress: String

    /** The SSH username, as the client sent it, untrusted. */
    public val sshUsername: RawUsername

    /** The fingerprint of the key the client proved, "SHA256:...". */
    public val keyFingerprint: String

    /** Adds [bytes] to the output; the next [SshServer.awaitEvents] sends what the client's window takes. */
    public fun queue(bytes: ByteArray)

    /**
     * Sends what fits of the queued output, then ends the connection the way the client expects: exit status, EOF,
     * close. The client gets a short time to close it itself before it ends anyway.
     */
    public fun closeGracefully(exitStatus: Int)

    /** Sends what fits and the [exitStatus], then frees everything; nothing may be called after it. */
    public fun closeNow(exitStatus: Int? = null)
}

/** A client's buffer, in or out. */
public enum class Buffer {
    /** What the client sent and the program has not taken yet. What didn't fit is lost. */
    INPUT,

    /** What waits to be sent; it overflows past [MAX_QUEUED_OUTPUT_BYTES] unread. */
    OUTPUT,
}
