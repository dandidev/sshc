@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.internal.SshChannel
import io.github.dandidev.sshc.ssh.internal.SshChannelEvents
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val RETRIES = 200
private const val PAUSE_MICROSECONDS = 1000u
private const val CHUNK_BYTES = 64 * 1024
private const val MAX_CHUNKS = 200
private const val EXIT_STATUS = 3

/** The listener of a channel in a test, writing down what libssh's callbacks told it, and whether a store happened inside a send. */
private class RecordingEvents : SshChannelEvents {
    val stored = mutableListOf<String>()
    var inputEnds = 0
    var channelEnds = 0
    var windowOpens = 0
    var isSending = false
    var storedDuringSend = false

    override fun store(bytes: ByteArray) {
        stored += bytes.decodeToString()
        if (isSending) storedDuringSend = true
    }

    override fun handleInputEnd() {
        inputEnds++
    }

    override fun handleChannelEnd() {
        channelEnds++
    }

    override fun handleWindowOpen() {
        windowOpens++
    }
}

/**
 * What `LibSshChannel` makes of libssh's channel, measured against a real loopback connection with libssh 0.12.2:
 * what reaches the listener and when, what a send returns, and what a quit tells the client. Layer 2: the libssh
 * calls themselves are pinned one by one in the `Ssh<Function>Test` classes.
 */
class LibSshChannelTest {
    @Test
    fun `has not seen the input end while the client's input goes on`() = withChannel { _, channel ->
        assertFalse(channel.hasInputEnded)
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
        assertTrue(channel.hasInputEnded)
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
        repeat(RETRIES) { wrapped.session.pollWithoutWaiting(); usleep(PAUSE_MICROSECONDS) }
        assertEquals("early\n", channel.readWaitingOrNull()?.decodeToString())
    }

    @Test
    fun `gives nothing to read when nothing waits`() = withChannel { _, channel ->
        assertNull(channel.readWaitingOrNull())
    }

    @Test
    fun `gives nothing to read once a listener has taken what came`() = withListenedChannel { wrapped, channel, events ->
        wrapped.client.send("hello\n")
        pollUntil(wrapped) { events.stored.isNotEmpty() }
        assertNull(channel.readWaitingOrNull())
    }

    @Test
    fun `sends a small text whole and the client reads it`() = withChannel { wrapped, channel ->
        assertEquals(TEXT.length, channel.sendSomeOrNull(TEXT.encodeToByteArray()))
        assertEquals(TEXT, readFromServer(wrapped, TEXT.length))
    }

    @Test
    fun `sends only what fits a client that does not read and then sends 0`() = withChannel { wrapped, channel ->
        val chunk = ByteArray(CHUNK_BYTES) { 'x'.code.toByte() }
        var result = chunk.size
        var chunks = 0
        while (result == chunk.size && chunks < MAX_CHUNKS) {
            result = checkNotNull(channel.sendSomeOrNull(chunk))
            chunks++
        }
        assertTrue(result < chunk.size, "all $chunks chunks fitted")
        assertEquals(0, channel.sendSomeOrNull(chunk), "the full window still took bytes")
    }

    @Test
    fun `tells the listener that the window has room again once the client has read`() = withListenedChannel { wrapped, channel, events ->
        val chunk = ByteArray(CHUNK_BYTES) { 'x'.code.toByte() }
        repeat(MAX_CHUNKS) { channel.sendSomeOrNull(chunk) }
        val opensBefore = events.windowOpens
        repeat(RETRIES) {
            wrapped.client.readServerBytes()
            wrapped.session.pollWithoutWaiting()
            usleep(PAUSE_MICROSECONDS)
        }
        assertTrue(events.windowOpens > opensBefore, "no window callback after the client read")
    }

    @Test
    fun `fails a send with null after the peer has reset and a poll has read it`() = withChannel { wrapped, channel ->
        wrapped.client.reset()
        wrapped.session.pollWithoutWaiting()
        assertNull(channel.sendSomeOrNull(TEXT.encodeToByteArray()))
    }

    @Test
    fun `can call the listener back while it sends`() = withListenedChannel { wrapped, channel, events ->
        wrapped.client.send("input\n")
        events.isSending = true
        channel.sendSomeOrNull(TEXT.encodeToByteArray())
        events.isSending = false
        assertTrue(events.storedDuringSend, "the listener was not called during the send; stored: ${events.stored}")
    }

    @Test
    fun `tells the client the exit status then the end then the close`() = withChannel { wrapped, channel ->
        channel.sendExitStatus(EXIT_STATUS)
        channel.sendEof()
        channel.sendClose()
        assertEquals(EXIT_STATUS, wrapped.client.exitStatusOrNull())
        assertTrue(wrapped.client.hasServerEnded())
        assertTrue(wrapped.client.isChannelClosed())
    }

    @Test
    fun `fails the first send of a session when another client's end was not read yet and not after pollWithoutWaiting`() {
        val first = WrappedSession()
        val second = WrappedSession(first.server, first.watcher, ownsShared = false)
        try {
            val firstChannel = first.logIn()
            val secondChannel = second.logIn()
            assertNotNull(firstChannel)
            first.client.reset()
            val withoutPoll = List(2) { secondChannel.sendSomeOrNull(TEXT.encodeToByteArray()) }
            assertTrue(withoutPoll.any { it == null }, "no send failed without the poll: $withoutPoll")
        } finally {
            second.close()
            first.close()
        }
    }

    @Test
    fun `keeps the sends of a session working when another client's end was read first`() {
        val first = WrappedSession()
        val second = WrappedSession(first.server, first.watcher, ownsShared = false)
        try {
            first.logIn()
            val secondChannel = second.logIn()
            first.client.reset()
            second.session.pollWithoutWaiting()
            val results = List(3) { secondChannel.sendSomeOrNull(TEXT.encodeToByteArray()) }
            assertEquals(List(3) { TEXT.length }, results)
        } finally {
            second.close()
            first.close()
        }
    }

    private fun pollUntil(wrapped: WrappedSession, done: () -> Boolean) {
        repeat(RETRIES) {
            if (done()) return
            wrapped.session.pollWithoutWaiting()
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

    private inline fun withChannel(test: (WrappedSession, SshChannel) -> Unit) = withWrappedSession { wrapped ->
        test(wrapped, wrapped.logIn())
    }

    private inline fun withListenedChannel(test: (WrappedSession, SshChannel, RecordingEvents) -> Unit) = withWrappedSession { wrapped ->
        val channel = wrapped.logIn()
        val events = RecordingEvents()
        channel.listen(events)
        test(wrapped, channel, events)
    }

    private companion object {
        const val TEXT = "* someone left\r\n"
    }
}
