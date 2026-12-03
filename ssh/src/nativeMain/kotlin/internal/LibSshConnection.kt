package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ConnectionEvent

// Most input waiting for the program. It only fills up if a client sends faster than the program gets
// around to it, so this bounds memory: the program's limits on messages guard against flooding.
internal const val MAX_INPUT_BYTES = 64 * 1024

// Most queued output kept for a client that isn't reading, before its output counts as overflowed.
internal const val MAX_QUEUED_OUTPUT_BYTES = 256 * 1024

/**
 * The connection of a finished login of [client], so that the program sees bytes in, output out and an end, as
 * [ConnectionEvent]s, the first of them the login, and none of libssh's ways. What came in and what waits to go out are
 * held here, each bounded: the input by [maxInputBytes], the output by [maxQueuedOutputBytes]. Its callbacks only
 * store; the server takes what they stored after the poll. It is over once, by [closeNow] or by the end that
 * [takeEvents] reports: either frees everything at once and [onClose] stops the server counting the client. Reactor
 * thread only.
 */
internal class LibSshConnection(
    client: Client,
    private val session: SshSession,
    private val channel: SshChannel,
    private val onClose: () -> Unit,
    private val maxInputBytes: Int = MAX_INPUT_BYTES,
    private val maxQueuedOutputBytes: Int = MAX_QUEUED_OUTPUT_BYTES,
) : ChannelListener {
    private val id = client.id
    private var unreportedLogin: Client? = client // who it is, kept only until it is reported
    // What the client sent, oldest first, and whether its input has ended; libssh can report the end before bytes it
    // still holds, so the end is kept apart and [takeEvents] gives it after them. The end weighs nothing, so it always fits.
    private val input = ArrayDeque<ByteArray>()
    private var inputBytes = 0
    private var isInputEnded = false
    private val hasInput: Boolean get() = input.isNotEmpty() || isInputEnded
    private val overflowed = mutableSetOf<Buffer>()
    private val unreportedOverflows = mutableListOf<Buffer>()
    private var unsent = ByteArray(0) // output waiting for room in the client's window
    private var isWindowReopened = false // since the last flush began
    private var isEnded = false

    /** Whether something waits for [takeEvents], so that the server shouldn't wait. */
    val hasEvents: Boolean get() = unreportedLogin != null || hasInput || unreportedOverflows.isNotEmpty() || isEnded

    /** Whether output waits and the client's window has opened since the last [flush], so that the server shouldn't wait. */
    val canSendMore: Boolean get() = isWindowReopened && unsent.isNotEmpty()

    /** Starts listening to the client, with what it sent right after the shell request first. */
    fun startReading() = session.startReading(this)

    /**
     * Takes what happened since the last call: the login, once, the buffers that overflowed, what the client sent, and
     * the end, after which everything is freed and nothing may be called. The end is also found here, as a socket
     * libssh failed while polling gives no callback.
     */
    fun takeEvents(): List<ConnectionEvent> {
        val events = mutableListOf<ConnectionEvent>()
        unreportedLogin?.let { events += ConnectionEvent.Connected(it) }
        unreportedLogin = null
        unreportedOverflows.mapTo(events) { ConnectionEvent.Overflowed(id, it) }
        unreportedOverflows.clear()
        if (hasInput) {
            events += ConnectionEvent.Received(id, input.toList(), isEndOfInput = isInputEnded)
            input.clear()
            inputBytes = 0
            isInputEnded = false
        }
        if (hasEnded()) {
            events += ConnectionEvent.Ended(id, session.lastError)
            free()
        }
        return events
    }

    /** Sends what the client's window takes of the queued output, unless the connection has ended. */
    fun flush() {
        if (isEnded) return
        isWindowReopened = false
        writeWhatFits()
        if (unsent.size > maxQueuedOutputBytes) overflow(Buffer.OUTPUT)
    }

    /** Adds [bytes] to the output; the next [flush] sends what the client's window takes. */
    fun queue(bytes: ByteArray) {
        unsent += bytes
    }

    /** Sends what fits and the [exitStatus], then frees everything; nothing may be called after it. */
    fun closeNow(exitStatus: Int? = null) {
        writeWhatFits()
        exitStatus?.let(channel::sendExitStatus)
        free()
    }

    override fun onData(bytes: ByteArray) {
        if (bytes.size > maxInputBytes - inputBytes) {
            overflow(Buffer.INPUT)
            return
        }
        input.addLast(bytes)
        inputBytes += bytes.size
    }

    override fun onEof() {
        isInputEnded = true
    }

    override fun onChannelClose() {
        isEnded = true
    }

    // Another client's send can run the poll this comes in, and then nothing else may end the next wait.
    override fun onWindowOpen() {
        isWindowReopened = true
    }

    private fun overflow(buffer: Buffer) {
        if (overflowed.add(buffer)) unreportedOverflows += buffer
    }

    private fun hasEnded(): Boolean {
        if (!session.isConnected) isEnded = true
        return isEnded
    }

    private fun free() {
        session.close()
        onClose()
    }

    // What doesn't fit the client's window waits for a later send.
    private fun writeWhatFits() {
        if (unsent.isEmpty()) return
        if (!trySendUnsent()) isEnded = true
    }

    // Returns false if the channel failed. The poll a send runs can queue more output, which goes out too if there's room.
    private fun trySendUnsent(): Boolean {
        while (unsent.isNotEmpty()) {
            val written = channel.writeSomeOrNull(unsent) ?: return false
            if (written == 0) return true
            unsent = unsent.copyOfRange(written, unsent.size)
        }
        return true
    }
}
