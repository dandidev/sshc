package io.github.dandidev.sshc.ssh

/**
 * Something that happened to a client, as [SshServer.awaitEvents] reports it. For one client they come in this order:
 * [LoggedIn] first, then [Overflowed], [Received] and [Ended] as they happen, each [Overflowed] and the [Ended] once.
 */
public sealed interface SshEvent {
    /** The client the event is about. */
    public val client: ClientConnection

    /** The client has logged in and is the program's from now on, to close. */
    public data class LoggedIn(override val client: ClientConnection) : SshEvent

    /** The client sent [chunks], oldest first; [isEndOfInput] means it won't send anything after them. */
    public class Received(
        override val client: ClientConnection,
        public val chunks: List<ByteArray>,
        public val isEndOfInput: Boolean,
    ) : SshEvent

    /** The client's [buffer] ran full; the program should end it. A full input lost what didn't fit. */
    public data class Overflowed(override val client: ClientConnection, val buffer: Buffer) : SshEvent

    /**
     * The connection is over: a lost socket, a channel the client ended, a failed send, or a graceful close that has
     * finished or run out of time. [error] is libssh's explanation, such as `Socket error: disconnected`, or null.
     */
    public data class Ended(override val client: ClientConnection, val error: String?) : SshEvent
}
