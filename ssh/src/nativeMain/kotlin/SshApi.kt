package io.github.dandidev.sshc.ssh

import io.github.dandidev.sshc.ssh.internal.LibSshServer
import kotlin.time.Duration

// The API of the module `ssh`, the only thing it shows: calls go into [SshApi], what happens comes back as
// [SshApiEvent]s, and only data crosses, but for the clock that [SshApi.start] takes and the module reads.

/**
 * The one way into the module: the program names a client by its [ClientId], and the server behind it never shows.
 * [start] comes first, and nothing may be called after it returns false, or after [stop]. A call naming a client that
 * is closed or unknown does nothing. One thread makes the calls, except that [start] may come from another before it
 * begins, and [stop] from another once it has stopped.
 */
public object SshApi {
    internal var server = LibSshServer() // behind it, so that tests can put another one there

    /**
     * Starts the server; returns false if it can't run, having logged why; the log must be running already.
     * [maxConnections] counts logins in progress too, [awaitEvents] also wakes when [wakeFd] is readable, as for the
     * shutdown pipe, and the time a login or a graceful close runs out is read from [clock], monotonic.
     */
    public fun start(
        port: String,
        hostkey: String,
        maxConnections: Int,
        wakeFd: Int,
        clock: () -> Duration,
    ): Boolean = server.start(port, hostkey, maxConnections, wakeFd, clock)

    /**
     * Sends what waits to go out, waits for activity for at most [timeout], [Duration.ZERO] not at all and
     * [Duration.INFINITE] without a limit, advances the logins, and returns what happened. It waits less when a time
     * of its own runs out sooner, and not at all when something is already waiting to be reported or a login has more
     * to do at once.
     */
    public fun awaitEvents(timeout: Duration): List<SshApiEvent> = server.awaitEvents(timeout)

    /**
     * Sends [bytes] to [client] as soon as it can take them: at the next [awaitEvents] at the earliest. A client that
     * isn't reading is reported with [SshApiEvent.Overflowed].
     */
    public fun send(client: ClientId, bytes: ByteArray): Unit = server.send(client, bytes)

    /**
     * Sends what fits of the waiting output, then ends the connection the way the client expects, with [exitStatus].
     * The client gets a short time to close it itself; [SshApiEvent.Ended] follows, and the program still closes it
     * with [closeNow].
     */
    public fun closeGracefully(client: ClientId, exitStatus: Int): Unit =
        server.closeGracefully(client, exitStatus)

    /**
     * Sends what fits and the [exitStatus], then frees the connection. Nothing new is reported about [client]; a list
     * [awaitEvents] has returned already may still hold events of it.
     */
    public fun closeNow(client: ClientId, exitStatus: Int? = null): Unit = server.closeNow(client, exitStatus)

    /** Closes the logins in progress and stops listening; every client must have been closed before. */
    public fun stop(): Unit = server.stop()
}

/** The name of one logged-in client, never used for another. */
public value class ClientId(public val number: Long)

/**
 * A logged-in client as data: who it is. Nothing can be called on it; what is done to it goes through [SshApi], by its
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
 * Something that happened to a client, as [SshApi.awaitEvents] reports it. For one client they come in this order:
 * [LoggedIn] first, then [Overflowed], [Received] and [Ended] as they happen, each [Overflowed] and the [Ended] once.
 */
public sealed interface SshApiEvent {
    /** The id of the client the event is about. */
    public val clientId: ClientId

    /** The [client] has logged in and is the program's from now on, to close. */
    public data class LoggedIn(public val client: Client) : SshApiEvent {
        override val clientId: ClientId get() = client.id
    }

    /** The client sent [chunks], oldest first; [isEndOfInput] means it won't send anything after them. */
    public class Received(
        override val clientId: ClientId,
        public val chunks: List<ByteArray>,
        public val isEndOfInput: Boolean,
    ) : SshApiEvent

    /** The client's [buffer] ran full; the program should end it. A full input lost what didn't fit. */
    public data class Overflowed(override val clientId: ClientId, val buffer: Buffer) : SshApiEvent

    /**
     * The connection is over: a lost socket, a channel the client ended, a failed send, or a graceful close that has
     * finished or run out of time. [error] is libssh's explanation, such as `Socket error: disconnected`, or null; it
     * can repeat what the client sent.
     */
    public data class Ended(override val clientId: ClientId, val error: String?) : SshApiEvent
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

    /** Returns the name as UTF-8 text, with a replacement character for each byte that isn't. */
    public fun toText(): String = bytes.decodeToString()

    override fun equals(other: Any?): Boolean = other is RawUsername && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = toText()
}
