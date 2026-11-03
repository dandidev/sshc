@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import libssh.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Most unsent output kept for a client that isn't reading, before giving up on it.
private const val MAX_UNSENT_BYTES = 256 * 1024

// How long a client that asked to quit gets to close the connection itself.
private val QUIT_GRACE = 2.seconds

private const val EXIT_STATUS_OK = 0

// What libssh expects a message callback to return.
private const val MESSAGE_HANDLED = 0
private const val MESSAGE_NOT_HANDLED = 1

/**
 * One established SSH connection: owns its libssh handles and everything their callbacks need.
 *
 * It's the boundary between libssh and the chat: it turns channel callbacks into calls on [chat],
 * keeps what the client's window has no room for yet, and frees everything in the right order.
 * Reactor thread only, as libssh requires.
 */
internal class Connection(
    val session: ssh_session,
    private val channel: ssh_channel,
    val peerIp: String,
    user: ChatUser,
    columns: Int,
    hub: Hub,
    private val clock: () -> Duration,
) {
    private val chat = ChatSession(user, hub, Terminal(::write, { user.profile }, columns), clock)

    var closed = false
        private set

    /** Why the server is throwing this client out, if it is. */
    var dropReason: DropReason? = null
        private set

    private val ref = StableRef.create(this)
    private val callbacks = nativeHeap.alloc<ssh_channel_callbacks_struct>() // must outlive the channel
    private var unsent = ByteArray(0)
    private var quitDeadline: Duration? = null

    init {
        callbacks.size = sizeOf<ssh_channel_callbacks_struct>().convert() // ssh_callbacks_init is a macro
        callbacks.userdata = ref.asCPointer()
        callbacks.channel_data_function = onData
        callbacks.channel_eof_function = onEof
        callbacks.channel_close_function = onClose
        ssh_set_channel_callbacks(channel, callbacks.ptr)
        ssh_set_message_callback(session, onMessage, ref.asCPointer())
    }

    /** Puts the user in the chat, which settles their final nick and queues the welcome. */
    fun joinChat() = chat.join()

    /**
     * Brings the state up to date, once per round. A dropped socket fires no channel callback, so it
     * has to be checked for. A user who quit is gone from the chat, even while the connection closes.
     */
    fun refresh() {
        val quitExpired = quitDeadline?.let { clock() >= it } ?: false
        if (ssh_is_connected(session) == 0 || quitExpired) closed = true
        if (closed || chat.quitRequested) chat.leave()
    }

    /**
     * Shows the user what's new and sends whatever the client's window now has room for. The only
     * way output leaves, and it must run outside libssh's poll: see [write].
     */
    fun deliver() {
        if (quitDeadline != null) return
        chat.deliver()
        flush()
        if (unsent.size > MAX_UNSENT_BYTES) drop(DropReason.NOT_READING)
        if (chat.quitRequested && !closed) beginQuit()
    }

    /**
     * Queues [text] for the next [deliver]. It never sends by itself: ssh_channel_write runs libssh's
     * poll, which can call back into this connection while the terminal is in the middle of its input.
     */
    fun write(text: String) {
        unsent += text.encodeToByteArray()
    }

    /** Sends what it can of the output, then frees all handles, after removing the session from [event]. */
    fun close(event: ssh_event?) {
        flush()
        ssh_event_remove_session(event, session)
        ssh_channel_close(channel)
        ssh_channel_free(channel)
        ssh_disconnect(session)
        ssh_free(session)
        nativeHeap.free(callbacks)
        ref.dispose()
    }

    /** Called by libssh with the client's [bytes]. A quit starts the end of the connection. */
    internal fun receive(bytes: ByteArray) {
        if (closed || chat.quitRequested) return
        chat.receive(bytes)
        chat.dropReason?.let(::drop)
    }

    /** Called by libssh when the client's terminal is now [columns] wide. */
    internal fun resize(columns: Int) = chat.resize(columns)

    /** Called by libssh when the client ends the channel. */
    internal fun channelEnded() {
        if (quitDeadline == null) closed = true // while quitting, the client closes the connection itself
    }

    private fun drop(reason: DropReason) {
        dropReason = reason
        closed = true
    }

    // ssh_channel_write takes only what fits the client's window; the rest waits for a later round.
    // Its poll can add output through write, which only ever adds to the end, so this keeps going
    // until there's nothing left or no more room.
    private fun flush() {
        while (unsent.isNotEmpty()) {
            val written = unsent.usePinned { ssh_channel_write(channel, it.addressOf(0), unsent.size.convert()) }
            if (written < 0) closed = true
            if (written <= 0) return
            unsent = unsent.copyOfRange(written, unsent.size)
        }
    }

    // Lets the client finish in its own time: closing the connection first would make ssh report an
    // error instead of the exit status.
    private fun beginQuit() {
        ssh_channel_request_send_exit_status(channel, EXIT_STATUS_OK)
        ssh_channel_send_eof(channel)
        ssh_channel_close(channel)
        quitDeadline = clock() + QUIT_GRACE
    }
}

private fun connectionOf(userdata: COpaquePointer?): Connection = userdata!!.asStableRef<Connection>().get()

private val onData = staticCFunction {
        _: ssh_session?, _: ssh_channel?, data: COpaquePointer?, len: UInt,
        _: Int, userdata: COpaquePointer? ->
    connectionOf(userdata).receive(data!!.reinterpret<ByteVar>().readBytes(len.toInt()))
    len.toInt()
}

// SSH requests after the handshake. libssh runs channel callbacks for these only with server
// callbacks set, so this is the way to see a resize. libssh refuses whatever isn't handled here.
private val onMessage = staticCFunction { _: ssh_session?, msg: ssh_message?, userdata: COpaquePointer? ->
    if (ssh_message_type(msg) == SSH_REQUEST_CHANNEL.toInt() &&
        ssh_message_subtype(msg) == SSH_CHANNEL_REQUEST_WINDOW_CHANGE.toInt()) {
        connectionOf(userdata).resize(usableColumns(ssh_message_channel_request_pty_width(msg)))
        MESSAGE_HANDLED
    } else MESSAGE_NOT_HANDLED
}

// Client sent EOF: just mark it, the reactor cleans up after the poll.
private val onEof = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    connectionOf(userdata).channelEnded()
}

// Channel closed (covers abrupt disconnects EOF may miss).
private val onClose = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    connectionOf(userdata).channelEnded()
}
