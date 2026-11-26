package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.RawUsername
import io.github.dandidev.sshc.ssh.SshEvent

/** Returns [text] as the bytes of a user name, as a test writes one. */
internal fun username(text: String) = RawUsername(text.encodeToByteArray())

/**
 * A logged-in client without SSH: a test makes the events of what the client sends and how its connection fares,
 * and reads what was sent to it, whether it was told to quit, and how it was closed. Output counts as sent at once,
 * as the server would send it before its next wait, and none during a quit until the close, as with the real client.
 */
internal class FakeClientConnection(
    name: String = "alice",
    override val clientAddress: String = "203.0.113.7:50001",
) : ClientConnection {
    override val sshUsername = username(name)
    override val keyFingerprint = "SHA256:$name"

    /** The exit status of the quit the client was told, if it was. */
    var quitStatus: Int? = null
        private set

    /** Whether the client was closed, and with which exit status. */
    var isClosed = false
        private set
    var closeStatus: Int? = null
        private set

    private var unsent = ""
    private var sent = ""

    /** Returns the event of the client sending [text], and, with [isEndOfInput], nothing after it. */
    fun sends(text: String, isEndOfInput: Boolean = false) =
        SshEvent.Received(this, listOf(text.encodeToByteArray()), isEndOfInput)

    /** Returns the event of the client saying it won't send anything more. */
    fun endsInput() = SshEvent.Received(this, emptyList(), isEndOfInput = true)

    /** Returns the event of the connection ending, with libssh's [error] if it gave one. */
    fun ends(error: String? = null) = SshEvent.Ended(this, error)

    /** What was sent since the last call. */
    fun takeSentText(): String = sent.also { sent = "" }

    override fun queue(bytes: ByteArray) {
        if (quitStatus == null) sent += bytes.decodeToString() else unsent += bytes.decodeToString()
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

/** Gives the visit what [received] holds, as the event loop does. */
internal fun Visit.receive(received: SshEvent.Received) = processReceived(received.chunks, received.isEndOfInput)
