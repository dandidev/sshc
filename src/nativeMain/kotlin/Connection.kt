@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import libssh.*
import kotlin.time.Duration

// One established SSH connection: owns its libssh handles and everything their callbacks need.
// Reactor thread only, as libssh requires.
class Connection(
    val session: ssh_session,
    private val channel: ssh_channel,
    val peerIp: String,
    user: ChatUser,
    columns: Int,
    hub: Hub,
    clock: () -> Duration,
) {
    val chat = ChatSession(user, hub, Terminal(::write, { user.profile }, columns), clock)

    var closed = false
        private set

    private val ref = StableRef.create(this)
    private val callbacks = nativeHeap.alloc<ssh_channel_callbacks_struct>() // must outlive the channel

    init {
        callbacks.size = sizeOf<ssh_channel_callbacks_struct>().convert() // ssh_callbacks_init is a macro
        callbacks.userdata = ref.asCPointer()
        callbacks.channel_data_function = onData
        callbacks.channel_eof_function = onEof
        callbacks.channel_close_function = onClose
        ssh_set_channel_callbacks(channel, callbacks.ptr)
        ssh_set_message_callback(session, onMessage, ref.asCPointer())
    }

    // A dropped socket fires no channel callback, so it has to be checked for.
    fun checkAlive() {
        if (ssh_is_connected(session) == 0) closed = true
    }

    fun write(text: String) {
        val bytes = text.encodeToByteArray()
        bytes.usePinned { ssh_channel_write(channel, it.addressOf(0), bytes.size.convert()) }
    }

    fun close(event: ssh_event?) {
        ssh_event_remove_session(event, session)
        ssh_channel_close(channel)
        ssh_channel_free(channel)
        ssh_disconnect(session)
        ssh_free(session)
        nativeHeap.free(callbacks)
        ref.dispose()
    }

    internal fun receive(bytes: ByteArray) {
        if (closed) return
        chat.receive(bytes)
        if (chat.quitRequested) {
            ssh_channel_request_send_exit_status(channel, 0) // the user asked to leave: ssh exits with 0
            closed = true
        }
    }

    internal fun markClosed() {
        closed = true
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
// callbacks set, so this is the way to see a resize. Returning 1 leaves libssh to refuse the rest.
private val onMessage = staticCFunction { _: ssh_session?, msg: ssh_message?, userdata: COpaquePointer? ->
    if (ssh_message_type(msg) == SSH_REQUEST_CHANNEL.toInt() &&
        ssh_message_subtype(msg) == SSH_CHANNEL_REQUEST_WINDOW_CHANGE.toInt()) {
        connectionOf(userdata).chat.resize(usableColumns(ssh_message_channel_request_pty_width(msg)))
        0
    } else 1
}

// Client sent EOF: just mark it, the reactor cleans up after the poll.
private val onEof = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    connectionOf(userdata).markClosed()
}

// Channel closed (covers abrupt disconnects EOF may miss).
private val onClose = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    connectionOf(userdata).markClosed()
}
