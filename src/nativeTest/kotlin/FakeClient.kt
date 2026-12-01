package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.text.RawText

/** Returns [text] as the bytes of a user name, as a test writes one. */
internal fun username(text: String) = RawText(text.encodeToByteArray())

/**
 * A logged-in client of a [FakeSshServer]: a test makes the events of what the client sends and how its connection fares,
 * and reads what was sent to it and how it was closed. Output counts as sent at once, as the server would send it
 * before its next wait. Once closed, nothing done to it counts.
 */
internal class FakeClient(
    val id: ClientId,
    name: String,
    val clientAddress: String,
    val keyFingerprint: String = "SHA256:$name",
    val shortKeyFingerprint: String = name,
) {
    val sshUsername = username(name)

    /** This client as the program is told of it. */
    val loggedInClient = Client(id, clientAddress, sshUsername, keyFingerprint, shortKeyFingerprint)

    /** The event of this client having logged in. */
    val loggedIn = ConnectionEvent.LoggedIn(loggedInClient)

    /** Whether the client was closed, and with which exit status. */
    var isClosed = false
        private set
    var closeStatus: Int? = null
        private set

    private var sent = ""

    /** Returns the event of the client sending [text], and, with [isEndOfInput], nothing after it. */
    fun sends(text: String, isEndOfInput: Boolean = false) =
        ConnectionEvent.Received(id, listOf(text.encodeToByteArray()), isEndOfInput)

    /** Returns the event of the client saying it won't send anything more. */
    fun endsInput() = ConnectionEvent.Received(id, emptyList(), isEndOfInput = true)

    /** Returns the event of the client's [buffer] running full. */
    fun overflows(buffer: Buffer) = ConnectionEvent.Overflowed(id, buffer)

    /** Returns the event of the connection ending, with libssh's [error] if it gave one. */
    fun ends(error: String? = null) = ConnectionEvent.Ended(id, error)

    /** What was sent since the last call. */
    fun takeSentText(): String = sent.also { sent = "" }

    /** Takes [bytes] as output for the client. */
    fun queue(bytes: ByteArray) {
        if (isClosed) return
        sent += bytes.decodeToString()
    }

    /** Closes the client. */
    fun closeNow(exitStatus: Int?) {
        if (isClosed) return
        closeStatus = exitStatus
        isClosed = true
    }
}
