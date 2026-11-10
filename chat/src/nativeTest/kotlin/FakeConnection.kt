package io.github.dandidev.sshc.chat

/**
 * A user's connection without a network: a test plays what the user sends and how the connection fares,
 * and reads what the chat queued, what was sent, and how the connection ended.
 */
internal class FakeConnection : Connection {
    /** Everything the chat queued since a test last cleared it, sent or not. */
    val screen = StringBuilder()

    override var overflow: LeaveReason? = null
    override var hasEnded = false

    /** The exit status of the quit the connection was told, if it was. */
    var quitStatus: Int? = null
        private set

    var isClosed = false
        private set
    var closeStatus: Int? = null
        private set

    private val received = mutableListOf<ByteArray>()
    private var hasInputEnded = false
    private var unsent = ""
    private var sent = ""

    /** The user sends [text]. */
    fun userSends(text: String) {
        received += text.encodeToByteArray()
    }

    /** The user says they won't send anything more. */
    fun userEndsInput() {
        hasInputEnded = true
    }

    /** What was sent since the last call. */
    fun takeSentText(): String = sent.also { sent = "" }

    override fun takeReceived(): Received {
        check(!isClosed) { "a closed connection was used" }
        return Received(received.toList(), hasInputEnded).also {
            received.clear()
            hasInputEnded = false
        }
    }

    override fun enqueue(bytes: ByteArray) {
        val text = bytes.decodeToString()
        screen.append(text)
        unsent += text
    }

    // Sends whenever asked, so that only the user decides when nothing may go out.
    override fun send() {
        sent += unsent
        unsent = ""
    }

    override fun quit(exitStatus: Int) {
        quitStatus = exitStatus
    }

    override fun close(exitStatus: Int?) {
        sent += unsent
        unsent = ""
        closeStatus = exitStatus
        isClosed = true
    }
}
