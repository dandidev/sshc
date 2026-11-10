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
 * What a client sent: bytes, or the end of its input.
 *
 * Both wait in the same store, but not always in the order the client sent them: libssh can report the
 * end while handing over bytes it already holds, so [LoggedInClient.takeInput] puts the end after all the
 * bytes taken with it. The end weighs nothing, so it fits even when the bytes have filled the store.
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
 * A client whose login is done, and everything its connection needs from libssh.
 *
 * It exists so that the program sees bytes in, output out, a quit and an end, and none of libssh's ways:
 * it listens to the [session]'s channel, keeps the input until the program takes it, keeps the output the
 * client's window has no room for yet, and takes a quit through its steps. Its callbacks only store and
 * signal. On [close] it frees the session, and [onClose] stops the server counting it. Reactor thread only.
 */
internal class LoggedInClient(
    private val session: SshSession,
    ready: LoginStatus.Ready,
    private val clock: () -> Duration,
    private val onClose: () -> Unit,
    maxInputBytes: Int = MAX_INPUT_BYTES,
    private val maxUnsentBytes: Int = MAX_UNSENT_BYTES,
) : SshClient, SshChannelEvents {
    private val channel = ready.channel
    private var onInput: () -> Unit = {}
    private val input = Inbox<Received>({ onInput() }, maxWeight = maxInputBytes, weight = Received::weight)
    private val output = OutputQueue()
    private var quitDeadline: Duration? = null
    private var isEnded = false

    override val clientIp: String get() = session.clientIp
    override val username: String = ready.username
    override val fingerprint: String = ready.fingerprint

    override var overflow: ClientOverflow? = null
        private set

    override val hasEnded: Boolean
        get() {
            if (!session.isConnected || isQuitOver()) isEnded = true
            return isEnded
        }

    /**
     * Starts listening, and picks up what the client sent before that: it can send right after its shell
     * request. Then lets the shared wait serve the whole session. Only in this order: reading can poll, and
     * only before the session joins the shared wait is that poll its own.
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

    override fun listen(onInput: () -> Unit) {
        this.onInput = onInput
        if (!input.isEmpty || isEnded) onInput()
    }

    override fun takeInput(): ClientInput {
        val received = input.takeAll()
        val bytes = received.filterIsInstance<Received.Bytes>().map { it.bytes }
        return ClientInput(bytes, hasEnded = Received.InputEnd in received) // the end after all the bytes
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
        quitDeadline = clock() + QUIT_GRACE
    }

    override fun close(exitStatus: Int?) {
        sendWhatFits()
        exitStatus?.let(channel::sendExitStatus)
        session.close()
        onClose()
    }

    /** Called by libssh with the client's [bytes]. Only stores them. */
    override fun store(bytes: ByteArray) {
        if (input.tryPut(Received.Bytes(bytes))) return
        overflow = ClientOverflow.INPUT
        onInput()
    }

    /** Called by libssh when the client won't send anything more, as with Ctrl-D. */
    override fun handleInputEnd() {
        input.tryPut(Received.InputEnd) // weighs nothing, so it always fits
    }

    /** Called by libssh when the client ends the channel. While quitting, the client closes the connection itself. */
    override fun handleChannelEnd() {
        if (quitDeadline == null) isEnded = true
        onInput()
    }

    // What doesn't fit the client's window waits for a later send.
    private fun sendWhatFits() {
        if (!output.trySendTo(channel)) isEnded = true
    }

    private fun isQuitOver(): Boolean = quitDeadline?.let { clock() >= it } ?: false
}
