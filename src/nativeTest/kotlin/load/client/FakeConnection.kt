package io.github.dandidev.sshc.load.client

/** A connection without SSH: a test says what the server did to it, and reads what the client sent. */
internal class FakeConnection : Connection {
    override var nick: String? = null
    override var isConnected = true
    override val socketFd = 7

    /** What the client sent, in order, as `say hi`, `private bob hi`, `go main`, `go @bob`, `quit`, `vanish` and `reset`. */
    val sent = mutableListOf<String>()

    /** How many times the client closed the connection: it must not, as the run closes them. */
    var closeCalls = 0
        private set

    override fun say(text: String) {
        sent += "say $text"
    }

    override fun sayPrivately(nick: String, text: String) {
        sent += "private $nick $text"
    }

    override fun goToMain() {
        sent += "go main"
    }

    override fun goToPrivate(nick: String) {
        sent += "go @$nick"
    }

    override fun quit() {
        sent += "quit"
    }

    override fun vanish() {
        sent += "vanish"
        isConnected = false
    }

    override fun reset() {
        sent += "reset"
        isConnected = false
    }

    override fun receiveAvailable(onLine: (String) -> Unit) {}

    override fun close() {
        closeCalls++
    }
}
