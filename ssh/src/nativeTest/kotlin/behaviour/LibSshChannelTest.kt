@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.internal.LibSshChannel
import io.github.dandidev.sshc.ssh.internal.ChannelListener
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

private const val QUIET_WAIT_MS = 100
private const val RETRIES = 200
private const val PAUSE_MICROSECONDS = 1000u
private const val CHUNK_BYTES = 64 * 1024
private const val MAX_CHUNKS = 200
private const val EXIT_STATUS = 3

/** The listener of a channel in a test, writing down what libssh's callbacks told it, and whether a store happened inside a send. */
private class RecordingEvents : ChannelListener {
    val stored = mutableListOf<String>()
    var inputEnds = 0
    var channelEnds = 0
    var windowOpens = 0
    var isSending = false
    var storedDuringSend = false

    override fun onData(bytes: ByteArray) {
        stored += bytes.decodeToString()
        if (isSending) storedDuringSend = true
    }

    override fun onEof() {
        inputEnds++
    }

    override fun onChannelClose() {
        channelEnds++
    }

    override fun onWindowOpen() {
        windowOpens++
    }
}

/**
 * What `LibSshChannel` makes of libssh's channel, measured against a real loopback connection with libssh 0.12.2:
 * what reaches the listener and when, what a send returns, and what the client is told at the end. Layer 2: the libssh
 * calls themselves are pinned one by one in the `Ssh<Function>Test` classes.
 */
class LibSshChannelTest {
    @Test
    fun `has not seen the input end while the client's input goes on`() = withChannel { _, channel ->
        assertFalse(channel.isEof)
    }

    @Test
    fun `passes what the client sent to the listener during a poll`() = withListenedChannel { wrapped, _, events ->
        wrapped.client.send("hello\n")
        pollUntil(wrapped) { events.stored.isNotEmpty() }
        assertEquals("hello\n", events.stored.joinToString(""))
    }

    @Test
    fun `tells the listener that the input ended when the client sends EOF`() = withListenedChannel { wrapped, channel, events ->
        wrapped.client.sendEof()
        pollUntil(wrapped) { events.inputEnds > 0 }
        assertEquals(1, events.inputEnds)
        assertTrue(channel.isEof)
    }

    @Test
    fun `tells the listener that the channel ended when the client closes it`() = withListenedChannel { wrapped, _, events ->
        wrapped.client.closeChannel()
        pollUntil(wrapped) { events.channelEnds > 0 }
        assertTrue(events.channelEnds > 0)
    }

    @Test
    fun `tells the listener that the window has room as the channel starts`() = withListenedChannel { wrapped, _, events ->
        pollUntil(wrapped) { events.windowOpens > 0 }
        assertTrue(events.windowOpens > 0)
    }

    @Test
    fun `gives the bytes that arrived before there was a listener`() = withChannel { wrapped, channel ->
        wrapped.client.send("early\n")
        repeat(RETRIES) { wrapped.session.pollNow(); usleep(PAUSE_MICROSECONDS) }
        assertEquals("early\n", channel.readAvailableOrNull()?.decodeToString())
    }

    @Test
    fun `gives nothing to read when nothing waits`() = withChannel { _, channel ->
        assertNull(channel.readAvailableOrNull())
    }

    @Test
    fun `gives nothing to read once a listener has taken what came`() = withListenedChannel { wrapped, channel, events ->
        wrapped.client.send("hello\n")
        pollUntil(wrapped) { events.stored.isNotEmpty() }
        assertNull(channel.readAvailableOrNull())
    }

    @Test
    fun `sends a small text whole and the client reads it`() = withChannel { wrapped, channel ->
        assertEquals(TEXT.length, channel.writeSomeOrNull(TEXT.encodeToByteArray()))
        assertEquals(TEXT, readFromServer(wrapped, TEXT.length))
    }

    @Test
    fun `sends only what fits a client that does not read and then sends 0`() = withChannel { wrapped, channel ->
        val chunk = ByteArray(CHUNK_BYTES) { 'x'.code.toByte() }
        var result = chunk.size
        var chunks = 0
        while (result == chunk.size && chunks < MAX_CHUNKS) {
            result = checkNotNull(channel.writeSomeOrNull(chunk))
            chunks++
        }
        assertTrue(result < chunk.size, "all $chunks chunks fitted")
        assertEquals(0, channel.writeSomeOrNull(chunk), "the full window still took bytes")
    }

    @Test
    fun `tells the listener that the window has room again once the client has read`() = withListenedChannel { wrapped, channel, events ->
        val chunk = ByteArray(CHUNK_BYTES) { 'x'.code.toByte() }
        repeat(MAX_CHUNKS) { channel.writeSomeOrNull(chunk) }
        val opensBefore = events.windowOpens
        repeat(RETRIES) {
            wrapped.client.readServerBytes()
            wrapped.session.pollNow()
            usleep(PAUSE_MICROSECONDS)
        }
        assertTrue(events.windowOpens > opensBefore, "no window callback after the client read")
    }

    @Test
    fun `fails a send with null after the peer has reset and a poll has read it`() = withChannel { wrapped, channel ->
        wrapped.client.reset()
        wrapped.session.pollNow()
        assertNull(channel.writeSomeOrNull(TEXT.encodeToByteArray()))
    }

    @Test
    fun `can call the listener back while it sends`() = withListenedChannel { wrapped, channel, events ->
        wrapped.client.send("input\n")
        events.isSending = true
        channel.writeSomeOrNull(TEXT.encodeToByteArray())
        events.isSending = false
        assertTrue(events.storedDuringSend, "the listener was not called during the send; stored: ${events.stored}")
    }

    @Test
    fun `tells the client the exit status and with the session's close the end and the close`() = withChannel { wrapped, channel ->
        channel.sendExitStatus(EXIT_STATUS)
        wrapped.closeSession()
        assertEquals(EXIT_STATUS, wrapped.client.exitStatusOrNull())
        assertTrue(wrapped.client.hasServerEnded())
        assertTrue(wrapped.client.isChannelClosed())
    }

    @Test
    fun `does not fail the first sends of a session when another client's end was not read yet`() {
        // libssh itself fails them, as SshChannelWriteTest pins; the channel reads what is waiting first.
        val first = WrappedSession()
        val second = WrappedSession(first.server, first.poller, ownsShared = false)
        try {
            val firstChannel = first.logIn()
            val secondChannel = second.logIn()
            assertNotNull(firstChannel)
            first.client.reset()
            val results = List(2) { secondChannel.writeSomeOrNull(TEXT.encodeToByteArray()) }
            assertEquals(List(2) { TEXT.length }, results, "a send failed")
        } finally {
            second.close()
            first.close()
        }
    }

    @Test
    fun `keeps the sends of a session working when another client's end was read first`() {
        val first = WrappedSession()
        val second = WrappedSession(first.server, first.poller, ownsShared = false)
        try {
            first.logIn()
            val secondChannel = second.logIn()
            first.client.reset()
            second.session.pollNow()
            val results = List(3) { secondChannel.writeSomeOrNull(TEXT.encodeToByteArray()) }
            assertEquals(List(3) { TEXT.length }, results)
        } finally {
            second.close()
            first.close()
        }
    }

    @Test
    fun `brings no window callback with a send into a full window`() = withListenedChannel { _, channel, events ->
        fill(channel)
        repeat(RETRIES) { channel.writeSomeOrNull(TEXT.encodeToByteArray()); usleep(PAUSE_MICROSECONDS) }
        val opensBefore = events.windowOpens
        val results = List(RETRIES) { channel.writeSomeOrNull(TEXT.encodeToByteArray()) }
        assertEquals(List(RETRIES) { 0 }, results, "the window is not full")
        assertEquals(opensBefore, events.windowOpens)
    }

    @Test
    fun `takes another client's reopened window in during a send that sends nothing and leaves nothing to end the next wait`() {
        val first = WrappedSession()
        val second = WrappedSession(first.server, first.poller, ownsShared = false)
        try {
            val firstChannel = first.logIn()
            val secondChannel = second.logIn()
            val events = RecordingEvents()
            firstChannel.setListener(events)
            fill(secondChannel)
            fill(firstChannel)
            val opensBefore = events.windowOpens
            // Only the second channel's sends poll from here on, until the first client has long read all it got.
            repeat(RETRIES) {
                while (first.client.readServerBytes().isNotEmpty()) continue
                assertEquals(0, secondChannel.writeSomeOrNull(TEXT.encodeToByteArray()), "the second window took bytes")
                usleep(PAUSE_MICROSECONDS)
            }
            assertTrue(events.windowOpens > opensBefore, "no window callback during the other channel's sends")
            // The wait runs its whole time, so nothing the first client sent was left unread.
            val start = TimeSource.Monotonic.markNow()
            first.poller.waitForEvents(QUIET_WAIT_MS)
            assertTrue(start.elapsedNow() >= QUIET_WAIT_MS.milliseconds, "something ended the wait")
            assertTrue(checkNotNull(firstChannel.writeSomeOrNull(TEXT.encodeToByteArray())) > 0, "the first window is still full")
        } finally {
            second.close()
            first.close()
        }
    }

    // Sends to a client that does not read until its window takes nothing more.
    private fun fill(channel: LibSshChannel) {
        val chunk = ByteArray(CHUNK_BYTES) { 'x'.code.toByte() }
        var chunks = 0
        while (checkNotNull(channel.writeSomeOrNull(chunk)) > 0 && chunks < MAX_CHUNKS) chunks++
        assertEquals(0, channel.writeSomeOrNull(chunk), "the window is not full")
    }

    private fun pollUntil(wrapped: WrappedSession, done: () -> Boolean) {
        repeat(RETRIES) {
            if (done()) return
            wrapped.session.pollNow()
            usleep(PAUSE_MICROSECONDS)
        }
    }

    private fun readFromServer(wrapped: WrappedSession, length: Int): String {
        val received = StringBuilder()
        repeat(RETRIES) {
            if (received.length < length) {
                received.append(wrapped.client.readServerBytes().decodeToString())
                usleep(PAUSE_MICROSECONDS)
            }
        }
        return received.toString()
    }

    private inline fun withChannel(test: (WrappedSession, LibSshChannel) -> Unit) = withWrappedSession { wrapped ->
        test(wrapped, wrapped.logIn())
    }

    private inline fun withListenedChannel(test: (WrappedSession, LibSshChannel, RecordingEvents) -> Unit) = withWrappedSession { wrapped ->
        val channel = wrapped.logIn()
        val events = RecordingEvents()
        channel.setListener(events)
        test(wrapped, channel, events)
    }

    private companion object {
        const val TEXT = "* someone left\r\n"
    }
}
