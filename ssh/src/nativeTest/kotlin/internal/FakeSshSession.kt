package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.RawUsername

/** Returns [text] as the bytes of a user name, as a test writes one. */
internal fun username(text: String) = RawUsername(text.encodeToByteArray())

/**
 * A client's session without libssh: a test decides what the client sends and whether the socket still
 * works, and reads how the login answered.
 */
internal class FakeSshSession(override val clientAddress: String = "203.0.113.7:50022") : SshSession {
    /** How the session answered a request. */
    enum class Answer { SIGNATURE_ASKED, AUTH_ACCEPTED, CHANNEL_ACCEPTED, SHELL_ACCEPTED, REFUSED }

    override var isConnected = true

    override var lastError: String? = null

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

    override fun requestSignature() {
        answers += Answer.SIGNATURE_ASKED
    }

    override fun acceptAuthentication() {
        answers += Answer.AUTH_ACCEPTED
    }

    override fun acceptChannelOrNull(): SshChannel? {
        answers += Answer.CHANNEL_ACCEPTED
        return channel
    }

    override fun acceptShell() {
        answers += Answer.SHELL_ACCEPTED
    }

    override fun rejectRequest() {
        answers += Answer.REFUSED
    }

    override fun discardFurtherRequests() {
        isDiscardingRequests = true
    }

    /** Whether the shared wait serves the session, which [startReading] lets it after reading what came before. */
    var hasJoinedWatcher = false
        private set

    override fun startReading(listener: ChannelListener) {
        val channel = checkNotNull(channel) { "no channel to read" }
        channel.events = listener
        while (true) {
            val bytes = channel.readAvailableOrNull() ?: break
            listener.onData(bytes)
        }
        if (channel.isEof) listener.onEof()
        hasJoinedWatcher = true
    }

    override fun close() {
        isClosed = true
    }
}
