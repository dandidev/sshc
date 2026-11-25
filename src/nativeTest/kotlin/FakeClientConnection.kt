package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.RawUsername
import io.github.dandidev.sshc.ssh.Received
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ClientConnection

/** Returns [text] as the bytes of a user name, as a test writes one. */
internal fun username(text: String) = RawUsername(text.encodeToByteArray())

/**
 * A logged-in client without SSH: a test plays what the client sends and how its connection fares, and
 * reads what was sent to it, whether it was told to quit, and how it was closed.
 */
internal class FakeClientConnection(
    name: String = "alice",
    override val clientAddress: String = "203.0.113.7:50001",
) : ClientConnection {
    override val sshUsername = username(name)
    override val keyFingerprint = "SHA256:$name"
    override var overflowedBuffer: Buffer? = null
    override var disconnectReason: String? = null
    // Like the real client, it signals when its connection ends, as libssh gives the program no other sign.
    override var isDisconnected: Boolean
        get() = isEnded
        set(value) {
            isEnded = value
            if (value) onActivity()
        }

    private var isEnded = false

    /** The connection ends without a sign to the program, as a lost socket did before libssh's events were used. */
    fun endWithoutSignal() {
        isEnded = true
    }

    /** The exit status of the quit the client was told, if it was. */
    var quitStatus: Int? = null
        private set

    /** Whether the client was closed, and with which exit status. */
    var isClosed = false
        private set
    var closeStatus: Int? = null
        private set

    /** Whether the program listens to the client. */
    var isListenedTo = false
        private set

    private var onActivity: () -> Unit = {}
    private val received = mutableListOf<ByteArray>()
    private var hasInputEnded = false
    private var unsent = ""
    private var sent = ""

    /** The client sends [text]. */
    fun clientSends(text: String) {
        received += text.encodeToByteArray()
        onActivity()
    }

    /** The client says it won't send anything more. */
    fun clientEndsInput() {
        hasInputEnded = true
        onActivity()
    }

    /** What was sent since the last call. */
    fun takeSentText(): String = sent.also { sent = "" }

    override fun notifyOnActivity(onActivity: () -> Unit) {
        this.onActivity = onActivity
        isListenedTo = true
        if (received.isNotEmpty() || hasInputEnded) onActivity()
    }

    override fun takeReceived(): Received =
        Received(received.toList(), hasInputEnded).also {
            received.clear()
            hasInputEnded = false
        }

    override fun queue(bytes: ByteArray) {
        unsent += bytes.decodeToString()
    }

    override fun flush() {
        if (quitStatus != null) return
        sent += unsent
        unsent = ""
    }

    override fun closeGracefully(exitStatus: Int) {
        quitStatus = exitStatus
    }

    override fun closeNow(exitStatus: Int?) {
        sent += unsent
        unsent = ""
        closeStatus = exitStatus
        isClosed = true
    }
}
