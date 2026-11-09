package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.ssh.KeyExchangeStatus
import io.github.dandidev.sshc.ssh.SshChannel
import io.github.dandidev.sshc.ssh.SshRequest
import io.github.dandidev.sshc.ssh.SshSession

/**
 * A client's session without libssh: a test decides what the client sends and whether the socket still
 * works, and reads how the login or the connection answered.
 */
internal class FakeSshSession(override val clientIp: String = "203.0.113.7") : SshSession {
    /** How the session answered a request. */
    enum class Answer { SIGNATURE_ASKED, AUTH_ACCEPTED, CHANNEL_ACCEPTED, SHELL_ACCEPTED, REFUSED }

    override var isConnected = true

    /** What the key exchange reports. */
    var keyExchange: KeyExchangeStatus = KeyExchangeStatus.Done

    /** What the client has sent and nobody has taken yet, oldest first. */
    val requests = ArrayDeque<SshRequest>()

    /** The channel that opening one gives, or null if it can't be opened. */
    var channel: FakeSshChannel? = FakeSshChannel()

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

    override fun nextRequestOrNull(): SshRequest? = requests.removeFirstOrNull()

    override fun askForSignature() {
        answers += Answer.SIGNATURE_ASKED
    }

    override fun acceptAuth() {
        answers += Answer.AUTH_ACCEPTED
    }

    override fun acceptChannelOrNull(): SshChannel? {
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
