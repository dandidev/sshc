package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.ssh.SshChannel
import io.github.dandidev.sshc.ssh.SshChannelEvents

/**
 * A client's channel without libssh: a test decides what has arrived and how much the client's window
 * takes, plays libssh's callbacks through [events], and reads what was sent.
 */
internal class FakeSshChannel : SshChannel {
    /** What arrived before anyone listened, oldest first. */
    val waiting = ArrayDeque<ByteArray>()

    override var hasInputEnded = false

    /** How many more bytes the client's window takes. */
    var windowBytes = Int.MAX_VALUE

    /** Whether sending fails, as on a broken channel. */
    var isFailed = false

    /** Runs inside each send, as libssh's poll can, which may call back while sending. */
    var onSend: () -> Unit = {}

    /** Runs inside each read, before it returns what was waiting, as libssh's poll can. */
    var onRead: () -> Unit = {}

    var exitStatus: Int? = null
        private set
    var isEofSent = false
        private set
    var isCloseSent = false
        private set

    /** The listener, to play what libssh would report. */
    lateinit var events: SshChannelEvents
        private set

    private var sent = ByteArray(0)

    /** What was sent since the last call, as text. */
    fun takeSentText(): String = sent.decodeToString().also { sent = ByteArray(0) }

    override fun listen(events: SshChannelEvents) {
        this.events = events
    }

    override fun readWaitingOrNull(): ByteArray? {
        onRead()
        return waiting.removeFirstOrNull()
    }

    override fun sendSomeOrNull(bytes: ByteArray): Int? {
        onSend()
        if (isFailed) return null
        val count = minOf(bytes.size, windowBytes)
        sent += bytes.copyOf(count)
        windowBytes -= count
        return count
    }

    override fun sendExitStatus(status: Int) {
        exitStatus = status
    }

    override fun sendEof() {
        isEofSent = true
    }

    override fun sendClose() {
        isCloseSent = true
    }
}
