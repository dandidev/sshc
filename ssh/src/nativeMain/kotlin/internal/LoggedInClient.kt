package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.ClientInput
import io.github.dandidev.sshc.ssh.ClientOverflow
import io.github.dandidev.sshc.ssh.MAX_UNSENT_BYTES
import io.github.dandidev.sshc.ssh.SshClient
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Most input waiting for the program. It only fills up if a client sends faster than the program gets
// around to it, so this bounds memory: the program's limits on messages guard against flooding.
internal const val MAX_INPUT_BYTES = 64 * 1024

// How long a client that is quitting gets to close the connection itself.
internal val QUIT_GRACE = 2.seconds

/**
 * What a client sent: bytes, or the end of its input. libssh can report the end before bytes it still holds, so
 * [LoggedInClient.takeInput] puts it after them.
 */
private sealed interface Received {
    val weight: Int

    class Bytes(val bytes: ByteArray) : Received {
        override val weight: Int get() = bytes.size
    }

    data object InputEnd : Received {
        override val weight = 0
    }
}

/**
 * The [SshClient] of a finished login, so that the program sees bytes in, output out, a quit and an end, and none
 * of libssh's ways. Its callbacks only store and signal; [wakeAt] has the program wake when a quit runs out, and [onClose] stops the server counting it. Reactor thread
 * only.
 */
internal class LoggedInClient(
    private val session: SshSession,
    ready: LoginStatus.Ready,
    private val clock: () -> Duration,
    private val wakeAt: (Duration) -> Unit,
    private val onClose: () -> Unit,
    maxInputBytes: Int = MAX_INPUT_BYTES,
    private val maxUnsentBytes: Int = MAX_UNSENT_BYTES,
) : SshClient, SshChannelEvents {
    private val channel = ready.channel
    private var onActivity: () -> Unit = {}
    private val input = Inbox<Received>({ onActivity() }, maxWeight = maxInputBytes, weight = Received::weight)
    private val output = OutputQueue()
    private var quitDeadline: Duration? = null
    private var isEnded = false
    private var isEndSignalled = false

    override val clientIp: String get() = session.clientIp
    override val username: String = ready.username
    override val fingerprint: String = ready.fingerprint

    override var overflow: ClientOverflow? = null
        private set

    override val endError: String? get() = session.lastError

    override val hasEnded: Boolean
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
        if (isEndSignalled || !hasEnded) return
        isEndSignalled = true
        onActivity()
    }

    override fun listen(onActivity: () -> Unit) {
        this.onActivity = onActivity
        if (!input.isEmpty || isEnded) onActivity()
    }

    override fun takeInput(): ClientInput {
        val received = input.takeAll()
        val bytes = received.filterIsInstance<Received.Bytes>().map { it.bytes }
        return ClientInput(bytes, hasEnded = Received.InputEnd in received)
    }

    override fun enqueue(bytes: ByteArray) = output.enqueue(bytes)

    override fun send() {
        if (quitDeadline != null || isEnded) return
        sendWhatFits()
        if (output.unsentBytes > maxUnsentBytes) overflow = ClientOverflow.OUTPUT
    }

    // Lets the client finish in its own time: closing the connection first would make ssh report an
    // error instead of the exit status.
    override fun quit(exitStatus: Int) {
        channel.sendExitStatus(exitStatus)
        channel.sendEof()
        channel.sendClose()
        val deadline = clock() + QUIT_GRACE
        quitDeadline = deadline
        wakeAt(deadline)
    }

    override fun close(exitStatus: Int?) {
        sendWhatFits()
        exitStatus?.let(channel::sendExitStatus)
        session.close()
        onClose()
    }

    override fun store(bytes: ByteArray) {
        if (input.tryPut(Received.Bytes(bytes))) return
        overflow = ClientOverflow.INPUT
        onActivity()
    }

    override fun handleInputEnd() {
        input.tryPut(Received.InputEnd) // weighs nothing, so it always fits
    }

    // While quitting, the client closes the connection itself.
    override fun handleChannelEnd() {
        if (quitDeadline == null) isEnded = true
        onActivity()
    }

    // libssh also reports it at the start of every channel, with nothing waiting, so only waiting output counts.
    override fun handleWindowOpen() {
        if (output.unsentBytes > 0) onActivity()
    }

    // What doesn't fit the client's window waits for a later send.
    private fun sendWhatFits() {
        if (output.unsentBytes == 0) return
        // A write fails an innocent session if another connection has ended and no poll has read that: see SshSession.
        session.pollWithoutWaiting()
        if (!output.trySendTo(channel)) isEnded = true
    }

    private fun isQuitOver(): Boolean = quitDeadline?.let { clock() >= it } ?: false
}
