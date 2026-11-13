package io.github.dandidev.sshc.ssh

/** Most unsent output kept for a client that isn't reading, before it counts as an [ClientOverflow.OUTPUT]. */
public const val MAX_UNSENT_BYTES: Int = 256 * 1024

/**
 * A logged-in client, so the program never sees SSH: the window, libssh's input order and a quit's steps stay
 * behind it. The program must [close] it. Reactor thread only.
 */
public interface SshClient {
    /** The numeric address, or "unknown". */
    public val clientIp: String

    /** As the client sent it, untrusted. */
    public val username: String

    /** Of the key the client proved, "SHA256:...". */
    public val fingerprint: String

    /** [onInput] runs inside libssh's poll, so it must only signal; at once if something came before. Call it once. */
    public fun listen(onInput: () -> Unit)

    /** Everything since the last call, and whether the input ended after it. */
    public fun takeInput(): ClientInput

    /** Never sends: sending runs libssh's poll, see [send]. */
    public fun enqueue(bytes: ByteArray)

    /** What the window takes; call it outside input handling, as it can run libssh's poll. */
    public fun send()

    /** The program should end a client with a full store. */
    public val overflow: ClientOverflow?

    /** Lost socket, ended channel, failed send or finished [quit]; stays true. */
    public val hasEnded: Boolean

    /** The way the client expects: exit status, EOF, close; it gets a short time before [hasEnded] turns true anyway. */
    public fun quit(exitStatus: Int)

    /** Sends what fits and the [exitStatus], then frees everything; nothing may be called after it. */
    public fun close(exitStatus: Int? = null)
}

/** [hasEnded] means after all the [bytes]. */
public class ClientInput(public val bytes: List<ByteArray>, public val hasEnded: Boolean)

/** A client's store that ran full. */
public enum class ClientOverflow {
    /** The client sent more than the program took in time. What didn't fit is lost. */
    INPUT,

    /** The client left more than [MAX_UNSENT_BYTES] of its output unread. */
    OUTPUT,
}
