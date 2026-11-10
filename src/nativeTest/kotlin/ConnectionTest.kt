package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val DEFAULT_MAX_INPUT_BYTES = 64 * 1024

// A message from alice as the chat shows it: her colored nick, then the text up to the end of its line.
private val ALICE_SAID = Regex("alice\u001b\\[0m: ([^\r\u001b]*)")

/** One connection between a fake channel and a real chat, without libssh or sockets. */
class ConnectionTest {
    private val chat = Chat()
    private var now = Duration.ZERO
    private val session = FakeSshSession()
    private val channel = FakeSshChannel()

    // Another user in the chat, to see what reaches it.
    private val bobScreen = StringBuilder()
    private val bob = chat.newSession("SHA256:bob", "bob", { bobScreen.append(it) }, onEvents = {}, tryTakeMessage = { true })
        .also { it.join(); it.deliver(); bobScreen.clear() }

    // The chat session of the connection under test, and its output.
    private lateinit var alice: ChatSession
    private val output = OutputQueue()

    private fun newConnection(maxUnsentBytes: Int = MAX_UNSENT_BYTES, maxInputBytes: Int = DEFAULT_MAX_INPUT_BYTES): Connection {
        alice = chat.newSession("SHA256:alice", "alice", output::enqueue, onEvents = {}, tryTakeMessage = { true })
        return Connection(
            session, channel, alice, output, { now },
            onInput = {}, maxUnsentBytes = maxUnsentBytes, maxInputBytes = maxInputBytes,
        )
    }

    private fun connect(maxUnsentBytes: Int = MAX_UNSENT_BYTES, maxInputBytes: Int = DEFAULT_MAX_INPUT_BYTES) =
        newConnection(maxUnsentBytes, maxInputBytes).also { it.joinChat() }

    // What bob was shown since the last call.
    private fun bobSees(): String {
        bob.deliver()
        return bobScreen.toString().also { bobScreen.clear() }
    }

    // The messages from alice that bob was shown since the last call.
    private fun bobHeard(): List<String> = ALICE_SAID.findAll(bobSees()).map { it.groupValues[1] }.toList()

    private fun clientSends(text: String) = channel.events.store(text.encodeToByteArray())

    // A connection whose user has quit: the exit status is sent, and the client is to close it.
    private fun quitting(): Connection {
        val connection = connect()
        clientSends("/quit\r")
        connection.processInput()
        connection.sendOutput()
        assertEquals(0, channel.exitStatus, "quitting")
        channel.takeSentText()
        return connection
    }

    @Test
    fun `the session discards SSH requests from the start`() {
        newConnection()
        assertTrue(session.isDiscardingRequests)
    }

    @Test
    fun `bytes that arrived before the listener are picked up when joining`() {
        channel.waiting += "hello\r".encodeToByteArray()
        val connection = connect()
        connection.processInput()
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `an end of input that came before joining ends the session like a quit`() {
        channel.hasInputEnded = true
        val connection = connect()
        connection.processInput()
        connection.sendOutput()
        assertEquals(0, channel.exitStatus)
    }

    @Test
    fun `what the client sent before its end of input still counts`() {
        val connection = connect()
        clientSends("hello\r")
        channel.events.handleInputEnd()
        connection.processInput()
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `output that does not fit the client's window waits for a later round`() {
        val connection = connect()
        channel.windowBytes = 3
        connection.enqueueOutput("abcdef")
        connection.sendOutput()
        assertEquals("abc", channel.takeSentText())
        channel.windowBytes = 10
        connection.sendOutput()
        assertEquals("def", channel.takeSentText())
    }

    @Test
    fun `a client that leaves too much output unread is dropped for not reading`() {
        val connection = connect(maxUnsentBytes = 10)
        channel.windowBytes = 0
        connection.enqueueOutput("x".repeat(10))
        connection.sendOutput()
        assertNull(connection.dropReason, "at the limit")
        connection.enqueueOutput("x")
        connection.sendOutput()
        assertEquals(DropReason.NOT_READING, connection.dropReason)
        assertTrue(connection.shouldClose)
    }

    @Test
    fun `input over the limit drops the client and tells it why`() {
        val connection = connect(maxInputBytes = 8)
        clientSends("x".repeat(9))
        assertEquals(DropReason.INPUT_OVERFLOW, connection.dropReason)
        connection.close()
        assertTrue(channel.takeSentText().contains(DropReason.INPUT_OVERFLOW.userMessage!!))
    }

    @Test
    fun `a quit tells the client its exit status and gives it time to close`() {
        val connection = connect()
        clientSends("/quit\r")
        connection.processInput()
        connection.sendOutput()
        assertEquals(0, channel.exitStatus)
        assertTrue(channel.isEofSent)
        assertTrue(channel.isCloseSent)

        now += 1.seconds
        connection.refresh()
        assertFalse(connection.shouldClose, "within the grace period")
        now += 10.seconds
        connection.refresh()
        assertTrue(connection.shouldClose, "after the grace period")
    }

    @Test
    fun `a channel that fails to send closes the connection`() {
        val connection = connect()
        channel.isFailed = true
        connection.enqueueOutput("x")
        connection.sendOutput()
        assertTrue(connection.shouldClose)
        assertNull(connection.dropReason)
    }

    @Test
    fun `a dropped socket closes the connection and the user leaves`() {
        val connection = connect()
        bobSees()
        session.isConnected = false
        connection.refresh()
        assertTrue(connection.shouldClose)
        assertTrue(bobSees().contains(Regex("alice.* left")))
    }

    @Test
    fun `the end of the channel closes the connection`() {
        val connection = connect()
        channel.events.handleChannelEnd()
        assertTrue(connection.shouldClose)
    }

    @Test
    fun `closing sends what fits and closes the session`() {
        val connection = connect()
        connection.enqueueOutput("bye")
        connection.close()
        assertEquals("bye", channel.takeSentText())
        assertTrue(session.isClosed)
        assertTrue(connection.isClosed)
    }

    @Test
    fun `the end of the channel during a quit leaves closing to the client`() {
        val connection = quitting()
        channel.events.handleChannelEnd()
        assertFalse(connection.shouldClose)
    }

    @Test
    fun `nothing more is sent during a quit`() {
        val connection = quitting()
        connection.enqueueOutput("late")
        connection.sendOutput()
        assertEquals("", channel.takeSentText())
    }

    @Test
    fun `no events are delivered during a quit`() {
        val connection = quitting()
        bob.receive("hi\r".encodeToByteArray())
        connection.deliverEvents()
        assertEquals(0, output.unsentBytes, "nothing delivered")
        alice.deliver()
        assertTrue(output.unsentBytes > 0, "the event was waiting")
    }

    @Test
    fun `a connection that is to close does not begin a quit`() {
        val connection = connect()
        clientSends("/quit\r")
        connection.processInput()
        channel.events.handleChannelEnd()
        connection.sendOutput()
        assertNull(channel.exitStatus)
    }

    @Test
    fun `input that is still waiting after closing is ignored`() {
        val connection = connect()
        clientSends("hello\r")
        connection.close()
        connection.processInput()
        assertEquals(emptyList(), bobHeard())
    }

    @Test
    fun `a later drop reason replaces an earlier one`() {
        val connection = connect(maxUnsentBytes = 10, maxInputBytes = 8)
        clientSends("x".repeat(9))
        assertEquals(DropReason.INPUT_OVERFLOW, connection.dropReason)
        channel.windowBytes = 0
        connection.enqueueOutput("x".repeat(11))
        connection.sendOutput()
        assertEquals(DropReason.NOT_READING, connection.dropReason)
    }

    @Test
    fun `a failed send keeps the drop reason`() {
        val connection = connect(maxInputBytes = 8)
        clientSends("x".repeat(9))
        channel.isFailed = true
        connection.sendOutput()
        assertTrue(connection.shouldClose)
        assertEquals(DropReason.INPUT_OVERFLOW, connection.dropReason)
    }

    @Test
    fun `an end of input gets through even when the input is full`() {
        val connection = connect(maxInputBytes = 8)
        clientSends("12345678")
        channel.events.handleInputEnd()
        assertNull(connection.dropReason, "a full input, not an overflow")
        connection.processInput()
        connection.sendOutput()
        assertEquals(0, channel.exitStatus)
    }

    @Test
    fun `a closed connection still counts as one to close`() {
        val connection = connect()
        connection.close()
        assertTrue(connection.shouldClose, "or the reactor would serve it on a freed channel")
    }

    @Test
    fun `bytes that were waiting count even when the end of input is reported while reading them`() {
        channel.waiting += "hello\r".encodeToByteArray()
        var isEndReported = false
        channel.onRead = {
            if (!isEndReported) channel.events.handleInputEnd()
            isEndReported = true
        }
        val connection = connect()
        connection.processInput()
        assertEquals(listOf("hello"), bobHeard())
    }
}
