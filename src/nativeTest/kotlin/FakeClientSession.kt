package io.github.dandidev.sshc

/**
 * A client's session without libssh: a test decides whether the socket still works, and reads what the
 * login or the connection did with the session.
 */
internal class FakeClientSession(override val clientIp: String = "203.0.113.7") : ClientSession {
    override var isConnected = true
    var isDiscardingRequests = false
        private set
    var isClosed = false
        private set

    override fun discardRequests() {
        isDiscardingRequests = true
    }

    override fun joinPoller() {} // only the reactor calls it

    override fun close() {
        isClosed = true
    }
}
