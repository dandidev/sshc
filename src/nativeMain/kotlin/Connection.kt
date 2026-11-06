@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import libssh.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Most unsent output kept for a client that isn't reading, before giving up on it.
internal const val MAX_UNSENT_BYTES = 256 * 1024

// Most input waiting for the reactor. It only fills up if a client sends faster than the reactor
// gets around to it, so this bounds memory: the limits on messages guard against flooding.
private const val MAX_INPUT_BYTES = 64 * 1024

// How long a client that asked to quit gets to close the connection itself.
private val QUIT_GRACE = 2.seconds

private const val EXIT_STATUS_OK = 0
private const val READ_BUFFER_BYTES = 4096

// What a libssh message callback returns when it has dealt with the message, so that no reply is sent.
private const val SSH_MESSAGE_HANDLED = 0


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
    val clientIp: String,
    user: ChatUser,
    hub: Hub,
    private val clock: () -> Duration,
    private val onInput: () -> Unit,
    private val maxUnsentBytes: Int = MAX_UNSENT_BYTES,
    maxInputBytes: Int = MAX_INPUT_BYTES,
) {
    private val input = Inbox<ByteArray>(onInput, maxWeight = maxInputBytes, weight = { it.size })
    private val chat = ChatSession(user, hub, ::enqueueOutput, clock)

    var shouldClose = false
        private set

    /** Why the server is throwing this client out, if it is. */
    var dropReason: DropReason? = null
        private set

    private val ref = StableRef.create(this)
    private val callbacks = nativeHeap.alloc<ssh_channel_callbacks_struct>() // must outlive the channel
    private var unsent = ByteArray(0)
    private var quitDeadline: Duration? = null
    private var hasInputEnded = false
    /** Whether [close] has freed the handles, after which nothing else may be called. */
    var isReleased = false
        private set

    init {
        callbacks.size = sizeOf<ssh_channel_callbacks_struct>().convert() // ssh_callbacks_init is a macro
        callbacks.userdata = ref.asCPointer()
        callbacks.channel_data_function = onData
        callbacks.channel_eof_function = onEof
        callbacks.channel_close_function = onClose
        ssh_set_channel_callbacks(channel, callbacks.ptr)
        ssh_set_message_callback(session, discardSshMessage, null)
    }

    /**
     * Puts the user in the chat, which settles their final nick and queues the welcome. A client can
     * send right after its shell request, before the callbacks were set, so that's picked up here. Call
     * it before the session joins the shared poller: reading can poll, and only then is that poll its own.
     */
    fun joinChat() {
        chat.join()
        val buffer = ByteArray(READ_BUFFER_BYTES)
        while (true) {
            val count = buffer.usePinned { ssh_channel_read_nonblocking(channel, it.addressOf(0), buffer.size.convert(), 0) }
            if (count <= 0) break
            store(buffer.copyOf(count))
        }
        if (ssh_channel_is_eof(channel) != 0) handleInputEnd()
    }

    /**
     * Brings the state up to date, once per round. A dropped socket fires no channel callback, so it
     * has to be checked for. A user who quit is gone from the chat, even while the connection closes.
     */
    fun refresh() {
        val quitExpired = quitDeadline?.let { clock() >= it } ?: false
        if (ssh_is_connected(session) == 0 || quitExpired) shouldClose = true
        if (shouldClose || chat.isQuitRequested) chat.leave()
    }

    /**
     * Acts on what the client has sent. Runs even if the client has hung up since, because what it
     * sent before that still counts. Only then does the end of its input take effect.
     */
    fun processInput() {
        if (isReleased) return
        for (bytes in input.takeAll()) {
            if (shouldClose) break
            chat.receive(bytes)
            chat.dropReason?.let(::markDropped)
        }
        if (hasInputEnded) chat.handleInputEnd()
    }

    /** Turns the user's waiting events into output. */
    fun deliverEvents() {
        if (quitDeadline == null) chat.deliver()
    }

    /**
     * Sends whatever the client's window now has room for. The only way output leaves, and it must
     * run outside libssh's poll: see [enqueueOutput].
     */
    fun sendOutput() {
        if (quitDeadline != null) return
        flush()
        if (unsent.size > maxUnsentBytes) markDropped(DropReason.NOT_READING)
        if (chat.isQuitRequested && !shouldClose) beginQuit()
    }

    /**
     * Queues [text] for the next [sendOutput]. It never sends by itself: ssh_channel_write runs libssh's
     * poll, which can call back into this connection while it's in the middle of handling input.
     */
    fun enqueueOutput(text: String) {
        unsent += text.encodeToByteArray()
    }

    /** Sends what it can of the output, then frees all handles, after removing the session from [poller]. */
    fun close(poller: ssh_event?) {
        flush()
        ssh_event_remove_session(poller, session)
        ssh_channel_close(channel)
        ssh_channel_free(channel)
        ssh_disconnect(session)
        ssh_free(session)
        nativeHeap.free(callbacks)
        ref.dispose()
        isReleased = true
    }

    /** Called by libssh with the client's [bytes]. Only stores them: see [enqueueOutput]. */
    internal fun store(bytes: ByteArray) {
        if (input.tryPut(bytes)) return
        enqueueOutput("${DropReason.INPUT_OVERFLOW.userMessage}$CRLF") // only queues: close sends it
        markDropped(DropReason.INPUT_OVERFLOW)
        onInput()
    }

    /**
     * Called by libssh when the client won't send anything more, as with Ctrl-D. It takes effect in
     * [processInput], after what the client sent before it.
     */
    internal fun handleInputEnd() {
        hasInputEnded = true
        onInput()
    }

    /** Called by libssh when the client ends the channel. */
    internal fun handleChannelEnd() {
        if (quitDeadline == null) shouldClose = true // while quitting, the client closes the connection itself
        onInput()
    }

    private fun markDropped(reason: DropReason) {
        dropReason = reason
        shouldClose = true
    }

    // ssh_channel_write takes only what fits the client's window; the rest waits for a later round.
    // Its poll can add output through enqueueOutput, which only ever adds to the end, so this keeps going
    // until there's nothing left or no more room.
    private fun flush() {
        while (unsent.isNotEmpty()) {
            val written = unsent.usePinned { ssh_channel_write(channel, it.addressOf(0), unsent.size.convert()) }
            if (written < 0) shouldClose = true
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

// Without a callback libssh keeps every request it gets after the login, such as opening another channel,
// until someone takes it, and here no one does. Replying would add output that a client can leave unread.
private val discardSshMessage = staticCFunction { _: ssh_session?, _: ssh_message?, _: COpaquePointer? -> SSH_MESSAGE_HANDLED }

private fun connectionOf(userdata: COpaquePointer?): Connection = userdata!!.asStableRef<Connection>().get()

private val onData = staticCFunction {
        _: ssh_session?, _: ssh_channel?, data: COpaquePointer?, len: UInt,
        _: Int, userdata: COpaquePointer? ->
    connectionOf(userdata).store(data!!.reinterpret<ByteVar>().readBytes(len.toInt()))
    len.toInt()
}

// Client sent EOF: it still has to read our exit status, so this ends the connection the way a quit does.
private val onEof = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    connectionOf(userdata).handleInputEnd()
}

// Channel closed (covers abrupt disconnects EOF may miss).
private val onClose = staticCFunction { _: ssh_session?, _: ssh_channel?, userdata: COpaquePointer? ->
    connectionOf(userdata).handleChannelEnd()
}
