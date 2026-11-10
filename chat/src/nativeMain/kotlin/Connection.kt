package io.github.dandidev.sshc.chat

/**
 * A user's connection, as the chat needs it: what the user sent comes in, the chat's text goes out, and
 * it can end.
 *
 * It exists so that the chat never knows how the bytes travel: whoever runs the chat gives each user a
 * connection, which today is SSH. Every call comes from the one thread that runs the chat.
 */
public interface Connection {
    /** Takes everything the user sent since the last call, and whether their input ended after it. */
    public fun takeReceived(): Received

    /** Adds [bytes] to the output. It never sends, so it's safe while handling input. */
    public fun enqueue(bytes: ByteArray)

    /** Sends what the other end has room for now, keeping the rest for a later call. */
    public fun send()

    /** Why the user must go because one of the connection's stores ran full, if one did. */
    public val overflow: LeaveReason?

    /** Whether the connection is over: lost, ended by the other end, or a [quit] is done. Once true, it stays true. */
    public val hasEnded: Boolean

    /** Ends the connection the way the other end expects, with [exitStatus]; it closes in its own time. */
    public fun quit(exitStatus: Int)

    /** Sends what fits of the output, and [exitStatus] if there is one, then frees the connection. */
    public fun close(exitStatus: Int? = null)
}

/** What a user sent since it was last asked: the [bytes] in order, and whether their input [hasInputEnded] after them. */
public class Received(public val bytes: List<ByteArray>, public val hasInputEnded: Boolean)
