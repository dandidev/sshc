package io.github.dandidev.sshc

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

/**
 * What a client sends that its connection acts on: bytes, or the end of its input.
 *
 * Both wait in the same store, so the end of the input comes after the bytes sent before it by
 * construction. The end weighs nothing, so it fits even when the bytes have filled the store.
 */
private sealed interface ClientInput {
    val weight: Int

    class Bytes(val bytes: ByteArray) : ClientInput {
        override val weight: Int get() = bytes.size
    }

    data object InputEnd : ClientInput {
        override val weight = 0
    }
}

/**
 * One established SSH connection: what its client sends goes to the chat, and the chat's output to the client.
 *
 * It's the boundary between the client's [channel] and the chat: it turns channel events into calls on
 * [chat], keeps what the client's window has no room for yet, and decides when the connection ends.
 * Reactor thread only, as libssh requires.
 */
internal class Connection(
    private val session: ClientSession,
    private val channel: ClientChannel,
    user: ChatUser,
    hub: Hub,
    private val clock: () -> Duration,
    private val onInput: () -> Unit,
    private val maxUnsentBytes: Int = MAX_UNSENT_BYTES,
    maxInputBytes: Int = MAX_INPUT_BYTES,
) : ChannelEvents {
    private val input = Inbox<ClientInput>(onInput, maxWeight = maxInputBytes, weight = ClientInput::weight)
    private val chat = ChatSession(user, hub, ::enqueueOutput, clock)

    /** Where the connection stands: each phase allows only what makes sense in it. */
    private sealed interface Phase {
        /** The user chats. */
        data object Open : Phase

        /** The user quit: the exit status is sent, and the client has until [deadline] to close the connection. */
        data class Quitting(val deadline: Duration) : Phase

        /** The reactor is to close the connection, for [dropReason] if the server throws the client out. */
        data class Ending(val dropReason: DropReason?) : Phase

        /** The session and its channel are freed, so nothing may touch them. */
        data object Closed : Phase
    }

    private var phase: Phase = Phase.Open
    private var unsent = ByteArray(0)

    /** The client's numeric address. */
    val clientIp: String get() = session.clientIp

    /** Whether the reactor is to close the connection, or already has: either way, it's done with it. */
    val shouldClose: Boolean get() = phase is Phase.Ending || phase == Phase.Closed

    /** Why the server is throwing this client out, if it is. */
    val dropReason: DropReason? get() = (phase as? Phase.Ending)?.dropReason

    /** Whether [close] has freed the session, after which nothing else may be called. */
    val isClosed: Boolean get() = phase == Phase.Closed

    // While quitting, the exit status is sent, and output would only follow it; once closed, there's no channel.
    private val isProducingOutput: Boolean get() = phase == Phase.Open || phase is Phase.Ending

    init {
        channel.listen(this)
        session.discardRequests()
    }

    /**
     * Puts the user in the chat, which settles their final nick and queues the welcome. A client can
     * send right after its shell request, before the callbacks were set, so that's picked up here. Call
     * it before the session joins the shared poller: reading can poll, and only then is that poll its own.
     */
    fun joinChat() {
        chat.join()
        while (true) {
            val bytes = channel.readWaitingOrNull() ?: break
            store(bytes)
        }
        if (channel.hasInputEnded) handleInputEnd()
    }

    /**
     * Brings the state up to date, once per round. A dropped socket fires no channel callback, so it
     * has to be checked for. A user who quit is gone from the chat, even while the connection closes.
     */
    fun refresh() {
        when (val current = phase) {
            Phase.Open -> if (!session.isConnected) end()
            is Phase.Quitting -> if (!session.isConnected || clock() >= current.deadline) end()
            is Phase.Ending, Phase.Closed -> {}
        }
        if (shouldClose || chat.isQuitRequested) chat.leave()
    }

    /**
     * Acts on what the client has sent. Runs even if the client has hung up since, because what it
     * sent before that still counts. Only then does the end of its input take effect.
     */
    fun processInput() {
        if (isClosed) return
        for (received in input.takeAll()) {
            if (shouldClose) break
            when (received) {
                is ClientInput.Bytes -> {
                    chat.receive(received.bytes)
                    chat.dropReason?.let(::markDropped)
                }
                ClientInput.InputEnd -> chat.handleInputEnd()
            }
        }
    }

    /** Turns the user's waiting events into output, unless the user has quit. */
    fun deliverEvents() {
        if (isProducingOutput) chat.deliver()
    }

    /**
     * Sends whatever the client's window now has room for. The only way output leaves, and it must
     * run outside libssh's poll: see [enqueueOutput].
     */
    fun sendOutput() {
        if (!isProducingOutput) return
        flush()
        if (unsent.size > maxUnsentBytes) markDropped(DropReason.NOT_READING)
        if (chat.isQuitRequested && phase == Phase.Open) beginQuit()
    }

    /**
     * Queues [text] for the next [sendOutput]. It never sends by itself: sending runs libssh's poll, which
     * can call back into this connection while it's in the middle of handling input.
     */
    fun enqueueOutput(text: String) {
        unsent += text.encodeToByteArray()
    }

    /** Sends what it can of the output, then frees the session with its channel. */
    fun close() {
        flush()
        session.close()
        phase = Phase.Closed
    }

    /** Called by libssh with the client's [bytes]. Only stores them: see [enqueueOutput]. */
    override fun store(bytes: ByteArray) {
        if (input.tryPut(ClientInput.Bytes(bytes))) return
        enqueueOutput("${DropReason.INPUT_OVERFLOW.userMessage}$CRLF") // only queues: close sends it
        markDropped(DropReason.INPUT_OVERFLOW)
        onInput()
    }

    /**
     * Called by libssh when the client won't send anything more, as with Ctrl-D. It takes effect in
     * [processInput], after what the client sent before it.
     */
    override fun handleInputEnd() {
        input.tryPut(ClientInput.InputEnd) // weighs nothing, so it always fits
    }

    /** Called by libssh when the client ends the channel. */
    override fun handleChannelEnd() {
        if (phase == Phase.Open) end() // while quitting, the client closes the connection itself
        onInput()
    }

    // A later drop reason replaces an earlier one.
    private fun markDropped(reason: DropReason) {
        if (phase != Phase.Closed) phase = Phase.Ending(reason)
    }

    // Ending without a reason keeps the one there may already be.
    private fun end() {
        if (phase == Phase.Open || phase is Phase.Quitting) phase = Phase.Ending(dropReason = null)
    }

    // The channel takes only what fits the client's window; the rest waits for a later round.
    // Sending runs libssh's poll, which can add output through enqueueOutput, which only ever adds to the
    // end, so this keeps going until there's nothing left or no more room.
    private fun flush() {
        while (unsent.isNotEmpty()) {
            val written = channel.sendSomeOrNull(unsent)
            if (written == null) {
                end()
                return
            }
            if (written == 0) return
            unsent = unsent.copyOfRange(written, unsent.size)
        }
    }

    // Lets the client finish in its own time: closing the connection first would make ssh report an
    // error instead of the exit status.
    private fun beginQuit() {
        channel.sendExitStatus(EXIT_STATUS_OK)
        channel.sendEof()
        channel.sendClose()
        phase = Phase.Quitting(deadline = clock() + QUIT_GRACE)
    }
}
