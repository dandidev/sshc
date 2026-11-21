package io.github.dandidev.sshc.load.client

/** A line without SSH: a test says what the server did to it, and reads how the client ended it. */
internal class FakeLink : Link {
    override var nick: String? = null
    override var isConnected = true
    override val socketFd = 7

    /** How the client ended the line, `vanish` or `reset`, or null if it did not. */
    var endedBy: String? = null
        private set

    /** How many times the client closed the line: it must not, as the run closes them. */
    var closeCalls = 0
        private set

    override fun receiveAvailable(onLine: (String) -> Unit) {}

    override fun vanish() {
        endedBy = "vanish"
        isConnected = false
    }

    override fun reset() {
        endedBy = "reset"
        isConnected = false
    }

    override fun close() {
        closeCalls++
    }
}
