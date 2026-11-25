package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.Received
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.MAX_QUEUED_OUTPUT_BYTES
import io.github.dandidev.sshc.ssh.ClientConnection
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Most input waiting for the program. It only fills up if a client sends faster than the program gets
// around to it, so this bounds memory: the program's limits on messages guard against flooding.
internal const val MAX_INPUT_BYTES = 64 * 1024

// How long a client that is quitting gets to close the connection itself.
internal val QUIT_GRACE = 2.seconds

/**
 * The [ClientConnection] of a finished login, so that the program sees bytes in, output out, a graceful close and an end, and none
 * of libssh's ways. What came in and what waits to go out are held here, each bounded: the input by [maxInputBytes],
 * the output by [maxQueuedOutputBytes]. Its callbacks only store and signal; [wakeAt] has the program wake when a quit
 * runs out, and [onClose] stops the server counting it. Reactor thread only.
 */
internal class LoggedInClient(
    private val session: SshSession,
    ready: LoginStatus.Ready,
    private val clock: () -> Duration,
    private val wakeAt: (Duration) -> Unit,
    private val onClose: () -> Unit,
    private val maxInputBytes: Int = MAX_INPUT_BYTES,
    private val maxQueuedOutputBytes: Int = MAX_QUEUED_OUTPUT_BYTES,
) : ClientConnection, SshChannelEvents {
    private val channel = ready.channel
    private var onActivity: () -> Unit = {}
    // What the client sent, oldest first, and whether its input has ended; libssh can report the end before bytes it
    // still holds, so the end is kept apart and [takeReceived] gives it after them. The end weighs nothing, so it always fits.
    private val input = ArrayDeque<ByteArray>()
    private var inputBytes = 0
    private var isInputEnded = false
    private val hasInput: Boolean get() = input.isNotEmpty() || isInputEnded
    private var unsent = ByteArray(0) // output waiting for room in the client's window
    private var quitDeadline: Duration? = null
    private var isEnded = false
    private var isEndSignalled = false

    override val ipAddress: String get() = session.clientIp
    override val sshUsername: String = ready.username
    override val keyFingerprint: String = ready.fingerprint

    override var overflowedBuffer: Buffer? = null
        private set

    override val disconnectReason: String? get() = session.lastError

    override val isDisconnected: Boolean
        get() {
            if (!session.isConnected || isQuitOver()) isEnded = true
            return isEnded
        }

    /**
     * Starts listening and picks up what came right after the shell request before joining the shared wait:
     * reading can poll, and only before that is the poll this session's own.
     */
    fun start() {
        channel.listen(this)
        while (true) {
            val bytes = channel.readWaitingOrNull() ?: break
            store(bytes)
        }
        if (channel.hasInputEnded) handleInputEnd()
        session.joinWatcher()
    }

    /**
     * Signals once, when the connection has ended without anything else telling the program: a socket libssh
     * failed while polling gives no callback, and a quit that went unanswered only runs out of time.
     */
    fun signalIfEnded() {
        if (isEndSignalled || !isDisconnected) return
        isEndSignalled = true
        onActivity()
    }

    override fun notifyOnActivity(onActivity: () -> Unit) {
        this.onActivity = onActivity
        if (hasInput || isEnded) onActivity()
    }

    override fun takeReceived(): Received {
        val taken = Received(input.toList(), isEndOfInput = isInputEnded)
        input.clear()
        inputBytes = 0
        isInputEnded = false
        return taken
    }

    override fun queue(bytes: ByteArray) {
        unsent += bytes
    }

    override fun flush() {
        if (quitDeadline != null || isEnded) return
        sendWhatFits()
        if (unsent.size > maxQueuedOutputBytes) overflowedBuffer = Buffer.OUTPUT
    }

    // Lets the client finish in its own time: closing the connection first would make ssh report an
    // error instead of the exit status.
    override fun closeGracefully(exitStatus: Int) {
        channel.sendExitStatus(exitStatus)
        channel.sendEof()
        channel.sendClose()
        val deadline = clock() + QUIT_GRACE
        quitDeadline = deadline
        wakeAt(deadline)
    }

    override fun closeNow(exitStatus: Int?) {
        sendWhatFits()
        exitStatus?.let(channel::sendExitStatus)
        session.close()
        onClose()
    }

    override fun store(bytes: ByteArray) {
        if (bytes.size > maxInputBytes - inputBytes) {
            overflowedBuffer = Buffer.INPUT
            onActivity()
            return
        }
        val wasEmpty = !hasInput
        input.addLast(bytes)
        inputBytes += bytes.size
        if (wasEmpty) onActivity()
    }

    override fun handleInputEnd() {
        val wasEmpty = !hasInput
        isInputEnded = true
        if (wasEmpty) onActivity()
    }

    // While quitting, the client closes the connection itself.
    override fun handleChannelEnd() {
        if (quitDeadline == null) isEnded = true
        onActivity()
    }

    // libssh also reports it at the start of every channel, with nothing waiting, so only waiting output counts.
    override fun handleWindowOpen() {
        if (unsent.isNotEmpty()) onActivity()
    }

    // What doesn't fit the client's window waits for a later send.
    private fun sendWhatFits() {
        if (unsent.isEmpty()) return
        // A write fails an innocent session if another connection has ended and no poll has read that: see SshSession.
        session.pollWithoutWaiting()
        if (!trySendUnsent()) isEnded = true
    }

    // Returns false if the channel failed. The poll a send runs can queue more output, which goes out too if there's room.
    private fun trySendUnsent(): Boolean {
        while (unsent.isNotEmpty()) {
            val written = channel.sendSomeOrNull(unsent) ?: return false
            if (written == 0) return true
            unsent = unsent.copyOfRange(written, unsent.size)
        }
        return true
    }

    private fun isQuitOver(): Boolean = quitDeadline?.let { clock() >= it } ?: false
}
