@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.internal.FakeServerEvents
import io.github.dandidev.sshc.ssh.internal.LOGIN_TIMEOUT
import io.github.dandidev.sshc.ssh.openSshServer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.rmdir
import platform.posix.unlink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

private const val TIMEOUT_MS = 400
private val SOON = 1000.milliseconds // well under the 2000 ms the tests wait for, so that a loaded machine still passes
private val NOT_BEFORE = 300.milliseconds

/**
 * What the program's `LibSshServer` joins and frees, measured against real loopback connections with libssh 0.12.2:
 * listening, the wait that its watcher gives, the logins it runs and hands over, the limit it enforces, and the order
 * in which `close` lets go. Layer 2: its parts (`SshListener`, `Connections`, `ActivityWatcher`) have tests of their own.
 */
class LibSshServerTest {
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
            assertNull(openSshServer(freePort().toString(), "$directory/missing", 1, { Duration.ZERO }, FakeServerEvents(), {}))
        } finally {
            rmdir(directory)
        }
    }

    @Test
    fun `is not opened when another server already listens on the port`() = withRunningServer { running ->
        val directory = createTempDirectory()
        val hostKey = "$directory/hostkey".also { writeHostKey(it) }
        try {
            assertNull(openSshServer(running.port.toString(), hostKey, 1, { Duration.ZERO }, FakeServerEvents(), {}))
        } finally {
            unlink(hostKey)
            rmdir(directory)
        }
    }

    @Test
    fun `wakes the wait when a client connects`() = withRunningServer { running ->
        val client = TcpProbe.startConnecting(running.port)
        try {
            assertTrue(elapsed { running.server.waitForActivity(TIMEOUT_MS * 5) } < SOON, "it waited")
        } finally {
            TcpProbe.close(client)
        }
    }

    @Test
    fun `waits out the timeout when nothing happens`() = withRunningServer { running ->
        assertTrue(elapsed { running.server.waitForActivity(TIMEOUT_MS) } >= NOT_BEFORE, "it returned early")
    }

    @Test
    fun `wakes the wait for another socket the program asked it to watch`() = withRunningServer { running ->
        withSocketPair { pair ->
            running.server.wakeWhenReadable(pair.watched)
            pair.makeReadable()
            assertTrue(elapsed { running.server.waitForActivity(TIMEOUT_MS * 5) } < SOON, "it waited")
        }
    }

    @Test
    fun `hands over a client that has logged in and reports its key`() = withRunningServer { running ->
        val raw = RawClient(running.port)
        try {
            val client = running.logIn(raw)
            assertEquals(RawClient.USER, client.username)
            assertEquals(listOf(RawClient.USER + " " + client.fingerprint), running.events.authenticated)
            assertEquals("127.0.0.1", client.clientIp)
            client.close()
        } finally {
            raw.close()
        }
    }

    @Test
    fun `has no more login work when nothing is going on`() = withRunningServer { running ->
        running.server.advanceLogins()
        assertFalse(running.server.hasMoreLoginWork)
    }

    @Test
    fun `tells the program when a login in progress has to be looked at again`() = withRunningServer { running ->
        val client = TcpProbe.startConnecting(running.port)
        try {
            running.server.waitForActivity(TIMEOUT_MS * 5)
            running.server.advanceLogins()
            assertEquals(listOf(running.now + LOGIN_TIMEOUT), running.wakes)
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
            running.server.waitForActivity(TIMEOUT_MS * 5)
            running.server.advanceLogins()
            assertEquals(listOf(LoginDropReason.TOO_MANY_CONNECTIONS), running.events.drops)
            assertTrue(TcpProbe.hasEnded(second))
        } finally {
            TcpProbe.close(second)
            client.close()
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
            running.server.waitForActivity(TIMEOUT_MS * 5)
            running.server.advanceLogins()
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
            running.logIn(raw).close()
        } finally {
            running.close()
            raw.close()
        }
        assertTrue(TcpProbe.isRefused(running.port))
    }

    private inline fun elapsed(action: () -> Unit) = TimeSource.Monotonic.markNow().let { start ->
        action()
        start.elapsedNow()
    }
}
