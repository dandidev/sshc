package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.RawUsername
import io.github.dandidev.sshc.ssh.SshApiEvent

/** Returns [text] as the bytes of a user name, as a test writes one. */
internal fun username(text: String) = RawUsername(text.encodeToByteArray())

/**
 * A logged-in client of a [FakeSshServer]: a test makes the events of what the client sends and how its connection fares,
 * and reads what was sent to it, whether it was told to quit, and how it was closed. Output counts as sent at once,
 * as the server would send it before its next wait, and none during a quit until the close, as with the real client.
 * Once closed, nothing done to it counts.
 */
internal class FakeClient(
    val id: ClientId,
    name: String,
    val clientAddress: String,
    val keyFingerprint: String = "SHA256:$name",
) {
    val sshUsername = username(name)

    /** This client as the program is told of it. */
    val loggedInClient = Client(id, clientAddress, sshUsername, keyFingerprint)

    /** The event of this client having logged in. */
    val loggedIn = SshApiEvent.LoggedIn(loggedInClient)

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
        SshApiEvent.Received(id, listOf(text.encodeToByteArray()), isEndOfInput)

    /** Returns the event of the client saying it won't send anything more. */
    fun endsInput() = SshApiEvent.Received(id, emptyList(), isEndOfInput = true)

    /** Returns the event of the connection ending, with libssh's [error] if it gave one. */
    fun ends(error: String? = null) = SshApiEvent.Ended(id, error)

    /** What was sent since the last call. */
    fun takeSentText(): String = sent.also { sent = "" }

    /** Takes [bytes] as output for the client. */
    fun queue(bytes: ByteArray) {
        if (isClosed) return
        if (quitStatus == null) sent += bytes.decodeToString() else unsent += bytes.decodeToString()
    }

    /** Tells the client to quit with [exitStatus]. */
    fun closeGracefully(exitStatus: Int) {
        if (isClosed) return
        quitStatus = exitStatus
    }

    /** Closes the client, with what waited sent first. */
    fun closeNow(exitStatus: Int?) {
        if (isClosed) return
        sent += unsent
        unsent = ""
        closeStatus = exitStatus
        isClosed = true
    }
}

/** Lets [client] in, as the event loop does once it has logged in. */
internal fun VisitRegistry.openOrNull(client: FakeClient): Visit? = openOrNull(client.loggedInClient)

/** Gives the visit what [received] holds, as the event loop does. */
internal fun Visit.receive(received: SshApiEvent.Received) = processReceived(received.chunks, received.isEndOfInput)
