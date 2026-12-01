package io.github.dandidev.sshc.ssh

import io.github.dandidev.sshc.ssh.internal.LibSshServer
import io.github.dandidev.sshc.text.Utf8
import kotlin.time.Duration

// The API of the module `ssh`, the only thing it shows: calls go to an [SshServer], what happens comes back as
// [ConnectionEvent]s, and only data crosses, but for the clock that [SshServer.startOrNull] takes and the module reads.

/**
 * A listening SSH server, and the one way into the module: its user names a client by its [ClientId], and what is
 * behind it never shows. Nothing may be called after [stop]. A call naming a client that is closed or unknown does
 * nothing. One thread makes the calls, except that [stop] may come from another once it has stopped. An interface, so
 * that a test can put a server of its own in its place.
 */
public interface SshServer {
    /**
     * Sends what waits to go out, waits for activity for at most [timeout], [Duration.ZERO] not at all and
     * [Duration.INFINITE] without a limit, advances the logins, and returns what happened. It waits less when a time
     * of its own runs out sooner, and not at all when something is already waiting to be reported, a login has more
     * to do at once or a client's window has opened for output that waits.
     */
    public fun awaitEvents(timeout: Duration): List<ConnectionEvent>

    /**
     * Sends [bytes] to [client] as soon as it can take them: at the next [awaitEvents] at the earliest. A client that
     * isn't reading is reported with [ConnectionEvent.Overflowed].
     */
    public fun send(client: ClientId, bytes: ByteArray)

    /**
     * Sends what fits and the [exitStatus], then frees the connection, without waiting for the client. Nothing new is
     * reported about [client]; a list [awaitEvents] has returned already may still hold events of it.
     */
    public fun closeNow(client: ClientId, exitStatus: Int? = null)

    /** Closes the logins in progress and stops listening; every client must have been closed or have ended before. */
    public fun stop()

    public companion object {
        /**
         * Returns a server listening on [port], or null if it can't run, having logged why; the log must be running
         * already. [maxConnections] counts logins in progress too, [awaitEvents] also wakes when [wakeFd] is
         * readable, as for the shutdown pipe, and the time a login runs out is read from [clock], monotonic. It may be
         * called on another thread than the one that then uses the server.
         */
        public fun startOrNull(
            port: String,
            hostkey: String,
            maxConnections: Int,
            wakeFd: Int,
            clock: () -> Duration,
        ): SshServer? = LibSshServer(port, hostkey, maxConnections, wakeFd, clock).takeIf { it.tryStart() }
    }
}

/** The name of one logged-in client, never used for another. */
public value class ClientId(public val number: Long)

/**
 * A logged-in client as data: who it is. Nothing can be called on it; what is done to it goes through [SshServer], by its
 * [id].
 */
public data class Client(
    public val id: ClientId,
    /** The client's numeric address and port, `ip:port`, or "unknown". */
    public val address: String,
    /** The SSH username, as the client sent it, untrusted. */
    public val username: RawUsername,
    /** The fingerprint of the key the client proved, "SHA256:...". */
    public val keyFingerprint: String,
)

/**
 * Something that happened to a client's connection, as [SshServer.awaitEvents] reports it. For one client they come in this order:
 * [LoggedIn] first, then [Overflowed] and [Received] as they happen, each [Overflowed] once, and [Ended] last.
 */
public sealed interface ConnectionEvent {
    /** The id of the client the event is about. */
    public val clientId: ClientId

    /** The [client] has logged in and is the program's from now on, until it closes it or it [Ended]. */
    public data class LoggedIn(public val client: Client) : ConnectionEvent {
        override val clientId: ClientId get() = client.id
    }

    /** The client sent [chunks], oldest first; [isEndOfInput] means it won't send anything after them. */
    public class Received(
        override val clientId: ClientId,
        public val chunks: List<ByteArray>,
        public val isEndOfInput: Boolean,
    ) : ConnectionEvent

    /** The client's [buffer] ran full; the program should end it. A full input lost what didn't fit. */
    public data class Overflowed(override val clientId: ClientId, val buffer: Buffer) : ConnectionEvent

    /**
     * The connection is over without the program having closed it: a lost socket, a channel the client ended or a
     * failed send. It is freed already, so nothing is left to do with it. [error] is libssh's explanation, such as
     * `Socket error: disconnected`, or null; it can repeat what the client sent.
     */
    public data class Ended(override val clientId: ClientId, val error: String?) : ConnectionEvent
}

/** A client's buffer, in or out. */
public enum class Buffer {
    /** What the client sent and the program has not taken yet. What didn't fit is lost. */
    INPUT,

    /** What waits to be sent to a client that isn't reading. */
    OUTPUT,
}

/**
 * An SSH user name as the client sent it, byte for byte and untrusted, so that whoever shows it decides what to make
 * of bytes that aren't text. Two are equal when their bytes are.
 */
public class RawUsername(bytes: ByteArray) {
    private val bytes = bytes.copyOf()

    /** Returns a copy of the bytes the client sent. */
    public fun toBytes(): ByteArray = bytes.copyOf()

    /** Returns the name as text, as [Utf8.decode] makes it of what the client sent. */
    public fun toText(): String = Utf8.decode(bytes)

    override fun equals(other: Any?): Boolean = other is RawUsername && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = toText()
}
