package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshApiEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val TEST_MAX_INPUT_BYTES = 8
private const val TEST_MAX_UNSENT_BYTES = 10
private val ALICE = Client(ClientId(1), "203.0.113.7:50022", username("alice"), "SHA256:alice")

/** One logged-in client against a fake session and channel: what the program gets of libssh's ways. */
class LibSshConnectionTest {
    private var now = Duration.ZERO
    private val session = FakeSshSession()
    private val channel = session.channel!!
    private var isCountedAsClosed = false

    private fun newClient() = LibSshConnection(
        ALICE, session, channel, { now },
        onClose = { isCountedAsClosed = true },
        maxInputBytes = TEST_MAX_INPUT_BYTES, maxQueuedOutputBytes = TEST_MAX_UNSENT_BYTES,
    )

    // A client as the program gets it: started.
    private fun handedOver() = newClient().also { it.startReading() }

    // A client whose login has been reported already, so that only what happens after counts.
    private fun reported() = handedOver().also { it.takeEvents() }

    private fun clientSends(text: String) = channel.events.onData(text.encodeToByteArray())

    // What the client sent since the events were last taken, or null if it sent nothing.
    private fun LibSshConnection.takeReceived(): SshApiEvent.Received? =
        takeEvents().filterIsInstance<SshApiEvent.Received>().singleOrNull()

    private fun LibSshConnection.takeText(): String =
        takeReceived()?.chunks.orEmpty().joinToString("") { it.decodeToString() }

    private fun LibSshConnection.takeOverflows(): List<Buffer> =
        takeEvents().filterIsInstance<SshApiEvent.Overflowed>().map { it.buffer }

    private fun LibSshConnection.takeEnd(): SshApiEvent.Ended? = takeEvents().filterIsInstance<SshApiEvent.Ended>().singleOrNull()

    @Test
    fun `bytes that arrived before the hand-over are picked up and reported`() {
        channel.waiting += "hello\r".encodeToByteArray()
        val client = handedOver()
        assertTrue(client.hasEvents)
        assertEquals("hello\r", client.takeText())
    }

    @Test
    fun `an end of input before the hand-over is picked up`() {
        channel.isEof = true
        val client = handedOver()
        assertEquals(true, client.takeReceived()?.isEndOfInput)
    }

    @Test
    fun `input that comes in pieces is reported together once`() {
        val client = handedOver()
        clientSends("a")
        clientSends("b")
        assertEquals(listOf("a", "b"), client.takeReceived()?.chunks?.map { it.decodeToString() })
        assertEquals(emptyList(), client.takeEvents())
        clientSends("c")
        assertEquals("c", client.takeText())
    }

    @Test
    fun `what the client sent before its end of input comes before the end`() {
        val client = handedOver()
        clientSends("hello\r")
        channel.events.onEof()
        val input = client.takeReceived()!!
        assertEquals("hello\r", input.chunks.single().decodeToString())
        assertTrue(input.isEndOfInput)
    }

    @Test
    fun `bytes that were waiting count even when the end of input is reported while reading them`() {
        channel.waiting += "hello\r".encodeToByteArray()
        var isEndReported = false
        channel.onRead = {
            if (!isEndReported) channel.events.onEof()
            isEndReported = true
        }
        val client = handedOver()
        val input = client.takeReceived()!!
        assertEquals("hello\r", input.chunks.single().decodeToString())
        assertTrue(input.isEndOfInput)
    }

    @Test
    fun `input over the limit is reported as an input overflow once`() {
        val client = handedOver()
        clientSends("12345678")
        assertEquals(emptyList(), client.takeOverflows(), "at the limit")
        clientSends("123456789")
        clientSends("123456789")
        assertEquals(listOf(Buffer.INPUT), client.takeOverflows())
        clientSends("123456789")
        assertEquals(emptyList(), client.takeOverflows(), "reported again")
    }

    @Test
    fun `input that would go over the limit is refused and what fits after it is kept`() {
        val client = handedOver()
        clientSends("123456")
        clientSends("123")
        clientSends("12")
        val events = client.takeEvents()
        assertEquals(listOf(Buffer.INPUT), events.filterIsInstance<SshApiEvent.Overflowed>().map { it.buffer })
        assertEquals(listOf(6, 2), events.filterIsInstance<SshApiEvent.Received>().single().chunks.map { it.size })
    }

    @Test
    fun `taking the input frees the limit`() {
        val client = handedOver()
        clientSends("12345678")
        client.takeEvents()
        clientSends("12345678")
        assertEquals(emptyList(), client.takeOverflows())
    }

    @Test
    fun `an end of input gets through even when the input is full`() {
        val client = handedOver()
        clientSends("12345678")
        channel.events.onEof()
        val events = client.takeEvents()
        assertTrue(events.none { it is SshApiEvent.Overflowed }, "$events")
        assertEquals(true, events.filterIsInstance<SshApiEvent.Received>().single().isEndOfInput)
    }

    @Test
    fun `an overflow comes before the input and the end after it`() {
        val client = reported()
        clientSends("12")
        clientSends("123456789")
        channel.events.onChannelClose()
        val events = client.takeEvents()
        assertEquals(
            listOf(SshApiEvent.Overflowed::class, SshApiEvent.Received::class, SshApiEvent.Ended::class),
            events.map { it::class },
        )
    }

    @Test
    fun `the login is reported first and once with what was sent before the hand-over after it`() {
        channel.waiting += "hello\r".encodeToByteArray()
        val client = handedOver()
        val events = client.takeEvents()
        assertEquals(SshApiEvent.LoggedIn(ALICE), events.first())
        assertEquals(listOf(SshApiEvent.LoggedIn::class, SshApiEvent.Received::class), events.map { it::class })
        assertEquals(emptyList(), client.takeEvents())
    }

    @Test
    fun `a client with nothing new has no events`() {
        val client = reported()
        assertFalse(client.hasEvents)
        assertEquals(emptyList(), client.takeEvents())
    }

    @Test
    fun `output that does not fit the client's window waits for a later send`() {
        val client = handedOver()
        channel.windowBytes = 3
        client.queue("abcdef".encodeToByteArray())
        client.flush()
        assertEquals("abc", channel.takeSentText())
        channel.windowBytes = 10
        client.flush()
        assertEquals("def", channel.takeSentText())
    }

    @Test
    fun `all the output is sent when the window has room`() {
        val client = handedOver()
        client.queue("hello ".encodeToByteArray())
        client.queue("world".encodeToByteArray())
        client.flush()
        assertEquals("hello world", channel.takeSentText())
    }

    @Test
    fun `output queued while sending goes out in the same send`() {
        val client = handedOver()
        client.queue("first ".encodeToByteArray())
        var isQueuedOnce = false
        channel.onSend = {
            if (!isQueuedOnce) client.queue("second".encodeToByteArray())
            isQueuedOnce = true
        }
        client.flush()
        assertEquals("first second", channel.takeSentText())
    }

    @Test
    fun `waiting output is counted in bytes not characters`() {
        val client = handedOver()
        channel.windowBytes = 0
        client.queue("é".repeat(TEST_MAX_UNSENT_BYTES / 2 + 1).encodeToByteArray())
        client.flush()
        assertEquals(listOf(Buffer.OUTPUT), client.takeOverflows())
    }

    @Test
    fun `a send with nothing to write writes nothing`() {
        val client = handedOver()
        client.flush()
        assertEquals(0, channel.writeCount)
    }

    @Test
    fun `a window that opens is no event and the waiting output goes with the next send`() {
        val client = reported()
        channel.windowBytes = 3
        client.queue("abcdef".encodeToByteArray())
        client.flush()
        channel.takeSentText()
        channel.windowBytes = 10
        channel.events.onWindowOpen()
        assertFalse(client.hasEvents)
        client.flush()
        assertEquals("def", channel.takeSentText())
    }

    @Test
    fun `unsent output over the limit is reported as an output overflow once`() {
        val client = handedOver()
        channel.windowBytes = 0
        client.queue("x".repeat(TEST_MAX_UNSENT_BYTES).encodeToByteArray())
        client.flush()
        assertEquals(emptyList(), client.takeOverflows(), "at the limit")
        client.queue("x".encodeToByteArray())
        client.flush()
        client.flush()
        assertEquals(listOf(Buffer.OUTPUT), client.takeOverflows())
    }

    @Test
    fun `a failed send ends the client`() {
        val client = reported()
        channel.isFailed = true
        client.queue("x".encodeToByteArray())
        client.flush()
        assertTrue(client.hasEvents)
        assertEquals(SshApiEvent.Ended(ALICE.id, null), client.takeEnd())
    }

    @Test
    fun `a lost socket ends the client with libssh's explanation`() {
        val client = handedOver()
        assertNull(client.takeEnd())
        session.lastError = "Socket error: disconnected"
        session.isConnected = false
        assertEquals(SshApiEvent.Ended(ALICE.id, "Socket error: disconnected"), client.takeEnd())
    }

    @Test
    fun `a lost socket is reported once`() {
        val client = handedOver()
        session.isConnected = false
        client.takeEvents()
        assertEquals(emptyList(), client.takeEvents())
    }

    @Test
    fun `a quit that was not answered is reported when its time is over`() {
        val client = handedOver()
        client.closeGracefully(0)
        now += 1.seconds
        assertNull(client.takeEnd(), "within the grace period")
        now += QUIT_GRACE
        assertTrue(client.takeEnd() != null)
    }

    @Test
    fun `the end of the channel ends the client`() {
        val client = reported()
        channel.events.onChannelClose()
        assertTrue(client.hasEvents)
        assertTrue(client.takeEnd() != null)
    }

    @Test
    fun `a quit tells the client its exit status and gives it time to close`() {
        val client = handedOver()
        client.closeGracefully(0)
        assertEquals(0, channel.exitStatus)
        assertTrue(channel.isEofSent)
        assertTrue(channel.isCloseSent)
        now += 1.seconds
        assertNull(client.takeEnd(), "within the grace period")
        now += QUIT_GRACE
        assertTrue(client.takeEnd() != null, "after the grace period")
    }

    @Test
    fun `a quit sends the waiting output before the exit status`() {
        val client = handedOver()
        var exitStatusAtWrite: Int? = -1
        channel.onSend = { exitStatusAtWrite = channel.exitStatus }
        client.queue("bye".encodeToByteArray())
        client.closeGracefully(0)
        assertEquals("bye", channel.takeSentText())
        assertNull(exitStatusAtWrite, "the exit status went first")
        assertEquals(0, channel.exitStatus)
    }

    @Test
    fun `a quit on a connection that has ended sends nothing and is reported as ended`() {
        val client = handedOver()
        session.isConnected = false
        client.closeGracefully(0)
        assertNull(channel.exitStatus)
        assertFalse(channel.isCloseSent)
        assertTrue(client.takeEnd() != null)
    }

    @Test
    fun `a quit's grace has a time it runs out at`() {
        val client = handedOver()
        assertNull(client.graceDeadline, "before the quit")
        now += 5.seconds
        client.closeGracefully(0)
        assertEquals(now + QUIT_GRACE, client.graceDeadline)
    }

    @Test
    fun `a quit whose end was reported has no time left to run out`() {
        val client = handedOver()
        client.closeGracefully(0)
        now += QUIT_GRACE
        client.takeEvents()
        assertNull(client.graceDeadline)
    }

    @Test
    fun `a client that closes during a quit has ended`() {
        val client = handedOver()
        client.closeGracefully(0)
        session.isConnected = false
        assertTrue(client.takeEnd() != null)
    }

    @Test
    fun `the end of the channel during a quit leaves closing to the client`() {
        val client = handedOver()
        client.closeGracefully(0)
        channel.events.onChannelClose()
        assertNull(client.takeEnd())
    }

    @Test
    fun `nothing is sent after a quit`() {
        val client = handedOver()
        client.closeGracefully(0)
        client.queue("late".encodeToByteArray())
        client.flush()
        assertEquals("", channel.takeSentText())
    }

    @Test
    fun `closing sends what fits and the exit status and frees the session`() {
        val client = handedOver()
        client.queue("bye".encodeToByteArray())
        client.closeNow(exitStatus = 1)
        assertEquals("bye", channel.takeSentText())
        assertEquals(1, channel.exitStatus)
        assertTrue(session.isClosed)
        assertTrue(isCountedAsClosed)
    }

    @Test
    fun `closing without an exit status sends none`() {
        val client = handedOver()
        client.closeNow()
        assertNull(channel.exitStatus)
        assertTrue(session.isClosed)
    }
}
