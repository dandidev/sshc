@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.internal.LOGIN_TIMEOUT
import io.github.dandidev.sshc.ssh.internal.WAKE_SLACK
import io.github.dandidev.sshc.ssh.startSshServer
import io.github.dandidev.sshc.ssh.takeLogged
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.rmdir
import platform.posix.unlink
import platform.posix.usleep

private const val TIMEOUT_MS = 400
private val SOON = 1000.milliseconds // well under the 2000 ms the tests wait for, so that a loaded machine still passes
private val NOT_BEFORE = 300.milliseconds
private const val TURN_PAUSE_MICROSECONDS = 1000u

/**
 * What the program's `LibSshServer` joins and frees, measured against real loopback connections with libssh 0.12.2:
 * listening, the wait that its poller gives, the logins it runs and hands over, the limit it enforces, and the order
 * in which `close` lets go. Layer 2: its parts (`SshAcceptor`, `ConnectionTable`, `Poller`) have tests of their own.
 */
class LibSshServerTest {
    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    // Whether an error of listening was logged, with libssh's reason.
    private fun listenErrorLogged() = takeLogged().any { it.startsWith("ERROR - - - listen error: ") }

    @Test
    fun `listens on its port so that a client can connect`() = withRunningServer { running ->
        val client = TcpProbe.startConnecting(running.port)
        try {
            assertTrue(TcpProbe.isEstablished(client))
        } finally {
            TcpProbe.close(client)
        }
    }

    @Test
    fun `is not opened when the host key file is missing`() {
        val directory = createTempDirectory()
        try {
            assertNull(startSshServer(freePort().toString(), "$directory/missing", 1, { Duration.ZERO }))
            assertTrue(listenErrorLogged())
        } finally {
            rmdir(directory)
        }
    }

    @Test
    fun `is not opened when another server already listens on the port`() = withRunningServer { running ->
        val directory = createTempDirectory()
        val hostKey = "$directory/hostkey".also { writeHostKey(it) }
        try {
            takeLogged() // the running server's own lines
            assertNull(startSshServer(running.port.toString(), hostKey, 1, { Duration.ZERO }))
            assertTrue(listenErrorLogged())
        } finally {
            unlink(hostKey)
            rmdir(directory)
        }
    }

    @Test
    fun `wakes the wait when a client connects`() = withRunningServer { running ->
        val client = TcpProbe.startConnecting(running.port)
        try {
            assertTrue(elapsed { running.server.awaitEvents(TIMEOUT_MS * 5) } < SOON, "it waited")
        } finally {
            TcpProbe.close(client)
        }
    }

    @Test
    fun `waits out the timeout when nothing happens`() = withRunningServer { running ->
        assertTrue(elapsed { running.server.awaitEvents(TIMEOUT_MS) } >= NOT_BEFORE, "it returned early")
    }

    @Test
    fun `wakes the wait for another socket the program asked it to watch`() = withRunningServer { running ->
        withSocketPair { pair ->
            running.server.alsoWakeOn(pair.watched)
            pair.makeReadable()
            assertTrue(elapsed { running.server.awaitEvents(TIMEOUT_MS * 5) } < SOON, "it waited")
        }
    }

    @Test
    fun `hands over a client that has logged in`() = withRunningServer { running ->
        val raw = RawClient(running.port)
        try {
            val client = running.logIn(raw)
            assertEquals(RawClient.USER, client.sshUsername.toText())
            assertTrue(client.clientAddress.matches(Regex("""127\.0\.0\.1:\d+""")), client.clientAddress)
            client.closeNow()
        } finally {
            raw.close()
        }
    }

    @Test
    fun `sends a client's queued output when it is next asked to wait`() = withRunningServer { running ->
        val raw = RawClient(running.port)
        try {
            val client = running.logIn(raw)
            client.queue("hello".encodeToByteArray())
            assertEquals("", raw.readServerBytes().decodeToString(), "sent before the wait")
            running.server.awaitEvents(0)
            assertEquals("hello", raw.awaitServerText("hello".length))
            client.closeNow()
        } finally {
            raw.close()
        }
    }

    @Test
    fun `ends the wait once a login in progress has run out of time`() = withRunningServer { running ->
        val client = TcpProbe.startConnecting(running.port)
        try {
            running.server.awaitEvents(TIMEOUT_MS * 5)
            running.now += LOGIN_TIMEOUT + WAKE_SLACK
            assertTrue(elapsed { running.server.awaitEvents(TIMEOUT_MS * 5) } < SOON, "it waited")
        } finally {
            TcpProbe.close(client)
        }
    }

    @Test
    fun `drops and closes a connection beyond the limit`() = withRunningServer(maxConnections = 1) { running ->
        val first = RawClient(running.port)
        val client = running.logIn(first)
        val second = TcpProbe.startConnecting(running.port)
        try {
            running.server.awaitEvents(TIMEOUT_MS * 5)
            assertTrue(takeLogged().any { it.startsWith("INFO 127.0.0.1:") && it.endsWith(" - - login dropped: too many connections") })
            assertTrue(TcpProbe.hasEnded(second))
        } finally {
            TcpProbe.close(second)
            client.closeNow()
            first.close()
        }
    }

    @Test
    fun `stops listening when it closes`() {
        val running = RunningServer()
        assertFalse(TcpProbe.isRefused(running.port), "refused while listening")
        running.close()
        assertTrue(TcpProbe.isRefused(running.port))
    }

    @Test
    fun `ends the logins in progress when it closes`() {
        val running = RunningServer()
        val client = TcpProbe.startConnecting(running.port)
        try {
            running.server.awaitEvents(TIMEOUT_MS * 5)
            assertFalse(TcpProbe.hasEnded(client, waitMs = 100), "ended before the close")
            running.close()
            assertTrue(TcpProbe.hasEnded(client))
        } finally {
            TcpProbe.close(client)
        }
    }

    @Test
    fun `closes after the clients it handed over were closed`() {
        val running = RunningServer()
        val raw = RawClient(running.port)
        try {
            running.logIn(raw).closeNow()
        } finally {
            running.close()
            raw.close()
        }
        assertTrue(TcpProbe.isRefused(running.port))
    }

    // What the client has received from the server once [length] bytes are there, or what came within the time.
    private fun RawClient.awaitServerText(length: Int): String {
        val start = TimeSource.Monotonic.markNow()
        var text = ""
        while (text.length < length && start.elapsedNow() < SOON) {
            text += readServerBytes().decodeToString()
            usleep(TURN_PAUSE_MICROSECONDS)
        }
        return text
    }

    private inline fun elapsed(action: () -> Unit) = TimeSource.Monotonic.markNow().let { start ->
        action()
        start.elapsedNow()
    }
}
