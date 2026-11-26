package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.MAX_QUEUED_OUTPUT_BYTES
import io.github.dandidev.sshc.ssh.RawUsername
import io.github.dandidev.sshc.ssh.SshEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Most input waiting for the program. It only fills up if a client sends faster than the program gets
// around to it, so this bounds memory: the program's limits on messages guard against flooding.
internal const val MAX_INPUT_BYTES = 64 * 1024

// How long a client that is quitting gets to close the connection itself.
internal val QUIT_GRACE = 2.seconds

/**
 * The [ClientConnection] of a finished login, so that the program sees bytes in, output out, a graceful close and an
 * end, as [SshEvent]s, and none of libssh's ways. What came in and what waits to go out are held here, each bounded:
 * the input by [maxInputBytes], the output by [maxQueuedOutputBytes]. Its callbacks only store; the server takes what
 * they stored after the poll, and [onClose] stops it counting the client. Reactor thread only.
 */
internal class LibSshConnection(
    private val session: SshSession,
    ready: LoginProgress.Completed,
    private val clock: () -> Duration,
    private val onClose: () -> Unit,
    private val maxInputBytes: Int = MAX_INPUT_BYTES,
    private val maxQueuedOutputBytes: Int = MAX_QUEUED_OUTPUT_BYTES,
) : ClientConnection, ChannelListener {
    private val channel = ready.channel
    // What the client sent, oldest first, and whether its input has ended; libssh can report the end before bytes it
    // still holds, so the end is kept apart and [takeEvents] gives it after them. The end weighs nothing, so it always fits.
    private val input = ArrayDeque<ByteArray>()
    private var inputBytes = 0
    private var isInputEnded = false
    private val hasInput: Boolean get() = input.isNotEmpty() || isInputEnded
    private val overflowed = mutableSetOf<Buffer>()
    private val unreportedOverflows = mutableListOf<Buffer>()
    private var unsent = ByteArray(0) // output waiting for room in the client's window
    private var quitDeadline: Duration? = null
    private var isEnded = false
    private var isEndReported = false

    override val clientAddress: String get() = session.clientAddress
    override val sshUsername: RawUsername = ready.username
    override val keyFingerprint: String = ready.fingerprint

    /** Whether something waits for [takeEvents], so that the server shouldn't wait. */
    val hasEvents: Boolean get() = hasInput || unreportedOverflows.isNotEmpty() || (isEnded && !isEndReported)

    /** The time a graceful close runs out, or null if none is running or the end has been reported already. */
    val graceDeadline: Duration? get() = quitDeadline.takeUnless { isEndReported }

    /**
     * Starts listening and picks up what came right after the shell request before joining the shared wait:
     * reading can poll, and only before that is the poll this session's own.
     */
    fun startReading() {
        channel.setListener(this)
        while (true) {
            val bytes = channel.readAvailableOrNull() ?: break
            onData(bytes)
        }
        if (channel.isEof) onEof()
        session.joinPoller()
    }

    /**
     * Takes what happened since the last call: the buffers that overflowed, what the client sent, and the end, once.
     * The end is also found here, as a socket libssh failed while polling gives no callback, and a quit that went
     * unanswered only runs out of time.
     */
    fun takeEvents(): List<SshEvent> {
        val events = mutableListOf<SshEvent>()
        unreportedOverflows.mapTo(events) { SshEvent.Overflowed(this, it) }
        unreportedOverflows.clear()
        if (hasInput) {
            events += SshEvent.Received(this, input.toList(), isEndOfInput = isInputEnded)
            input.clear()
            inputBytes = 0
            isInputEnded = false
        }
        if (!isEndReported && hasEnded()) {
            isEndReported = true
            events += SshEvent.Ended(this, session.lastError)
        }
        return events
    }

    /** Sends what the client's window takes of the queued output, unless the connection is ending. */
    fun flush() {
        if (quitDeadline != null || isEnded) return
        writeWhatFits()
        if (unsent.size > maxQueuedOutputBytes) overflow(Buffer.OUTPUT)
    }

    override fun queue(bytes: ByteArray) {
        unsent += bytes
    }

    // Lets the client finish in its own time: closing the connection first would make ssh report an
    // error instead of the exit status. The output goes first, as nothing is sent after the close, and a connection
    // that has ended gets nothing: its end is reported instead.
    override fun closeGracefully(exitStatus: Int) {
        writeWhatFits()
        if (hasEnded()) return
        channel.sendExitStatus(exitStatus)
        channel.sendEof()
        channel.sendClose()
        quitDeadline = clock() + QUIT_GRACE
    }

    override fun closeNow(exitStatus: Int?) {
        writeWhatFits()
        exitStatus?.let(channel::sendExitStatus)
        session.close()
        onClose()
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

    // While quitting, the client closes the connection itself.
    override fun onChannelClose() {
        if (quitDeadline == null) isEnded = true
    }

    // The poll this comes in already wakes the loop, and the next wait sends what waited first.
    override fun onWindowOpen() {}

    private fun overflow(buffer: Buffer) {
        if (overflowed.add(buffer)) unreportedOverflows += buffer
    }

    private fun hasEnded(): Boolean {
        if (!session.isConnected || isGracePeriodOver()) isEnded = true
        return isEnded
    }

    // What doesn't fit the client's window waits for a later send.
    private fun writeWhatFits() {
        if (unsent.isEmpty()) return
        // A write fails an innocent session if another connection has ended and no poll has read that: see SshSession.
        session.pollNow()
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

    private fun isGracePeriodOver(): Boolean = quitDeadline?.let { clock() >= it } ?: false
}
