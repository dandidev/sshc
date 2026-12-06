@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.ssh.internal.LOGIN_TIMEOUT
import io.github.dandidev.sshc.ssh.internal.WAKE_SLACK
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

private val TIMEOUT = 400.milliseconds
private val SOON = 1000.milliseconds // well under the 2000 ms the tests wait for, so that a loaded machine still passes
private val NOT_BEFORE = 300.milliseconds
private const val TURN_PAUSE_MICROSECONDS = 1000u
private const val NO_FD = -1 // for a server that never starts, which watches nothing
private const val SETTLING_TURNS = 200
// More than the window of a libssh client, 2 MiB, by less than the server keeps for a client that isn't reading.
private const val MORE_THAN_A_WINDOW_BYTES = 2 * 1024 * 1024 + 100 * 1024
private const val LAST_WORDS = "the last words"

/**
 * What the program's `LibSshServer` joins and frees, measured against real loopback connections with libssh 0.12.2:
 * listening, the wait that its poller gives, the logins it runs and hands over, the limit it enforces, and the order
 * in which `close` lets go. Layer 2: its parts `SshAcceptor` and `Poller` have tests of their own; `PendingLogins` and
 * `ConnectedClients` are tested through the server, in `LibSshServerRoundTest`.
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
            assertNull(SshServer.startOrNull(freePort().toString(), "$directory/missing", 1, listOf(NO_FD)) { Duration.ZERO })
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
            assertNull(SshServer.startOrNull(running.port.toString(), hostKey, 1, listOf(NO_FD)) { Duration.ZERO })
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
            assertTrue(elapsed { running.server.awaitEvents(TIMEOUT * 5) } < SOON, "it waited")
        } finally {
            TcpProbe.close(client)
        }
    }

    @Test
    fun `waits out the timeout when nothing happens`() = withRunningServer { running ->
        assertTrue(elapsed { running.server.awaitEvents(TIMEOUT) } >= NOT_BEFORE, "it returned early")
    }

    @Test
    fun `wakes the wait when the file descriptor to wake on is readable`() = withRunningServer { running ->
        running.wake.makeReadable()
        assertTrue(elapsed { running.server.awaitEvents(TIMEOUT * 5) } < SOON, "it waited")
    }

    @Test
    fun `wakes the wait when any other file descriptor to wake on is readable`() = withRunningServer { running ->
        running.otherWake.makeReadable()
        assertTrue(elapsed { running.server.awaitEvents(TIMEOUT * 5) } < SOON, "it waited")
    }

    @Test
    fun `hands over a client that has logged in`() = withRunningServer { running ->
        val raw = RawClient(running.port)
        try {
            val client = running.logIn(raw)
            assertEquals(RawClient.USER, client.client.username.toString())
            assertTrue(client.client.address.matches(Regex("""127\.0\.0\.1:\d+""")), client.client.address)
            running.server.closeNow(client.clientId)
        } finally {
            raw.close()
        }
    }

    @Test
    fun `sends a client's queued output when it is next asked to wait`() = withRunningServer { running ->
        val raw = RawClient(running.port)
        try {
            val client = running.logIn(raw).clientId
            running.server.send(client, "hello".encodeToByteArray())
            assertEquals("", raw.readServerBytes().decodeToString(), "sent before the wait")
            running.server.awaitEvents(Duration.ZERO)
            assertEquals("hello", raw.awaitServerText("hello".length))
            running.server.closeNow(client)
        } finally {
            raw.close()
        }
    }

    @Test
    fun `ends the wait once a login in progress has run out of time`() = withRunningServer { running ->
        val client = TcpProbe.startConnecting(running.port)
        try {
            running.server.awaitEvents(TIMEOUT * 5)
            running.now += LOGIN_TIMEOUT + WAKE_SLACK
            assertTrue(elapsed { running.server.awaitEvents(TIMEOUT * 5) } < SOON, "it waited")
        } finally {
            TcpProbe.close(client)
        }
    }

    @Test
    fun `drops and closes a connection beyond the limit`() = withRunningServer(maxConnections = 1) { running ->
        val first = RawClient(running.port)
        val client = running.logIn(first).clientId
        val second = TcpProbe.startConnecting(running.port)
        try {
            running.server.awaitEvents(TIMEOUT * 5)
            assertTrue(takeLogged().any { it.startsWith("INFO 127.0.0.1:") && it.endsWith(" - - login dropped: too many connections") })
            assertTrue(TcpProbe.hasEnded(second))
        } finally {
            TcpProbe.close(second)
            running.server.closeNow(client)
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
            running.server.awaitEvents(TIMEOUT * 5)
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
            running.server.closeNow(running.logIn(raw).clientId)
        } finally {
            running.close()
            raw.close()
        }
        assertTrue(TcpProbe.isRefused(running.port))
    }

    @Test
    fun `sends waiting text with no other event when a window opens during a send to another client`() {
        lateinit var server: WatchedServer
        val running = RunningServer(create = { port, hostKey, maxConnections, wakeFds, clock ->
            WatchedServer(port, hostKey, maxConnections, wakeFds, clock).also { server = it }
        })
        val bob = RawClient(running.port)
        val carol = RawClient(running.port)
        try {
            val bobId = running.logIn(bob).clientId
            val carolId = running.logIn(carol).clientId
            val (bobChannel, carolChannel) = server.channels
            // Neither reads yet, so both windows fill and the end of each text waits in the server.
            val text = ("x".repeat(MORE_THAN_A_WINDOW_BYTES) + LAST_WORDS).encodeToByteArray()
            server.send(bobId, text)
            server.send(carolId, text)
            repeat(SETTLING_TURNS) {
                server.awaitEvents(Duration.ZERO)
                usleep(TURN_PAUSE_MICROSECONDS)
            }
            val received = StringBuilder()
            var opened: TimeSource.Monotonic.ValueTimeMark? = null
            // Bob, first in each round, reads only once his turn is over, just before the send to Carol.
            carolChannel.beforeSend = {
                if (opened == null) {
                    repeat(SETTLING_TURNS) {
                        received.append(bob.readAll())
                        usleep(TURN_PAUSE_MICROSECONDS)
                    }
                    opened = TimeSource.Monotonic.markNow()
                }
            }
            server.awaitEvents(TIMEOUT * 10)
            val waited = checkNotNull(opened) { "nothing was sent to Carol" }.elapsedNow()
            assertEquals(0, bobChannel.lastSent, "Bob's window had room in his turn")
            assertEquals(0, carolChannel.lastSent, "Carol's window had room")
            assertFalse(LAST_WORDS in received, "Bob had everything before his window opened")
            assertTrue(waited < SOON, "it waited $waited with room for Bob's text")
            // The rounds that follow, as the program makes them, send it and what libssh holds of it.
            val start = TimeSource.Monotonic.markNow()
            while (!received.endsWith(LAST_WORDS) && start.elapsedNow() < SOON) {
                server.awaitEvents(Duration.ZERO)
                received.append(bob.readAll())
                usleep(TURN_PAUSE_MICROSECONDS)
            }
            assertTrue(received.endsWith(LAST_WORDS), "Bob's text did not arrive whole")
            server.closeNow(bobId)
            server.closeNow(carolId)
        } finally {
            running.close()
            bob.close()
            carol.close()
        }
    }

    // All that has arrived at the client, as text.
    private fun RawClient.readAll(): String =
        generateSequence { readServerBytes().takeIf { it.isNotEmpty() } }.joinToString("") { it.decodeToString() }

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
