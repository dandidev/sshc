package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.ClientChannel
import io.github.dandidev.sshc.ssh.ClientRequest
import io.github.dandidev.sshc.ssh.ClientSession
import io.github.dandidev.sshc.ssh.KeyExchangeStatus

/**
 * A client's session without libssh: a test decides what the client sends and whether the socket still
 * works, and reads how the login or the connection answered.
 */
internal class FakeClientSession(override val clientIp: String = "203.0.113.7") : ClientSession {
    /** How the session answered a request. */
    enum class Answer { SIGNATURE_ASKED, AUTH_ACCEPTED, CHANNEL_ACCEPTED, SHELL_ACCEPTED, REFUSED }

    override var isConnected = true

    /** What the key exchange reports. */
    var keyExchange: KeyExchangeStatus = KeyExchangeStatus.Done

    /** What the client has sent and nobody has taken yet, oldest first. */
    val requests = ArrayDeque<ClientRequest>()

    /** The channel that opening one gives, or null if it can't be opened. */
    var channel: FakeClientChannel? = FakeClientChannel()

    /** Every answer, in order. */
    val answers = mutableListOf<Answer>()

    var isOnlyPublicKeyAuthAllowed = false
        private set
    var isDiscardingRequests = false
        private set
    var isClosed = false
        private set

    override fun continueKeyExchange() = keyExchange

    override fun allowOnlyPublicKeyAuth() {
        isOnlyPublicKeyAuthAllowed = true
    }

    override fun nextRequestOrNull(): ClientRequest? = requests.removeFirstOrNull()

    override fun askForSignature() {
        answers += Answer.SIGNATURE_ASKED
    }

    override fun acceptAuth() {
        answers += Answer.AUTH_ACCEPTED
    }

    override fun acceptChannelOrNull(): ClientChannel? {
        answers += Answer.CHANNEL_ACCEPTED
        return channel
    }

    override fun acceptShell() {
        answers += Answer.SHELL_ACCEPTED
    }

    override fun refuse() {
        answers += Answer.REFUSED
    }

    override fun discardRequests() {
        isDiscardingRequests = true
    }

    override fun joinWatcher() {} // only the reactor calls it

    override fun close() {
        isClosed = true
    }
}
