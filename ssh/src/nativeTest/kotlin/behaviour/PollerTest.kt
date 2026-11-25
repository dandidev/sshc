@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.internal.Poller
import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_is_connected
import platform.posix.POLLIN
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

private const val TIMEOUT_MS = 400
private val SOON = 1000.milliseconds // well under the 2000 ms the tests wait for, so that a loaded machine still passes
private val NOT_BEFORE = 300.milliseconds

/**
 * What the program's `Poller` gives its reactor, measured with libssh 0.12.2: a wait that ends when a
 * watched socket is readable, or a watched session has something to serve, or the time is up. It is the one place
 * the reactor waits, so these are the times the reactor sleeps for.
 */
class PollerTest {
    @Test
    fun `returns at once for a watched socket that is readable`() = withWatcher { poller, readable, _ ->
        poller.addFd(readable.watched)
        readable.makeReadable()
        assertTrue(elapsedMs { poller.waitForEvents(TIMEOUT_MS * 5) } < SOON, "it waited")
    }

    @Test
    fun `waits out the timeout when everything watched is quiet`() = withWatcher { poller, _, quiet ->
        poller.addFd(quiet.watched)
        assertTrue(elapsedMs { poller.waitForEvents(TIMEOUT_MS) } >= NOT_BEFORE, "it returned early")
    }

    @Test
    fun `does not wait with timeout 0`() = withWatcher { poller, _, quiet ->
        poller.addFd(quiet.watched)
        assertTrue(elapsedMs { poller.waitForEvents(0) } < SOON, "it waited")
    }

    @Test
    fun `only wakes for a socket and leaves its bytes to be read`() = withWatcher { poller, readable, _ ->
        poller.addFd(readable.watched)
        readable.makeReadable()
        poller.waitForEvents(TIMEOUT_MS)
        assertTrue(readable.hasBytes(), "the poller took the bytes")
    }

    @Test
    fun `stops waking for a socket that was taken out`() = withWatcher { poller, readable, quiet ->
        poller.addFd(quiet.watched)
        poller.addFd(readable.watched)
        poller.removeFd(readable.watched)
        readable.makeReadable()
        assertTrue(elapsedMs { poller.waitForEvents(TIMEOUT_MS) } >= NOT_BEFORE, "it woke for the unwatched socket")
    }

    @Test
    fun `wakes and fails a watched session whose peer resets`() = withWatcher { poller, _, _ ->
        withLoggedInSession { _, client, session ->
            poller.addSession(session.handle)
            client.reset()
            assertTrue(elapsedMs { poller.waitForEvents(TIMEOUT_MS * 5) } < SOON, "it waited")
            assertEquals(0, ssh_is_connected(session.handle))
            poller.removeSession(session.handle)
        }
    }

    @Test
    fun `leaves a session that was taken out alone when its peer resets`() = withWatcher { poller, _, quiet ->
        poller.addFd(quiet.watched)
        withLoggedInSession { _, client, session ->
            poller.addSession(session.handle)
            poller.removeSession(session.handle)
            client.reset()
            assertTrue(elapsedMs { poller.waitForEvents(TIMEOUT_MS) } >= NOT_BEFORE, "it woke")
            assertTrue(ssh_is_connected(session.handle) != 0)
        }
    }

    @Test
    fun `runs the callbacks of a watched session while it waits`() = withWatcher { poller, _, _ ->
        withLoggedInSession { _, client, session ->
            withRecorder { recorder ->
                recorder.install(session.channel)
                poller.addSession(session.handle)
                client.send("hello\n")
                repeat(RETRIES) { if ("data:hello\n" !in recorder.events) poller.waitForEvents(PAUSE_MS) }
                assertTrue("data:hello\n" in recorder.events, recorder.events.toString())
                poller.removeSession(session.handle)
            }
        }
    }

    @Test
    fun `leaves a socket usable after it was taken out and the poller closed`() {
        val poller = Poller()
        val pair = SocketPair()
        try {
            poller.addFd(pair.watched)
            poller.removeFd(pair.watched)
            poller.close()
            pair.makeReadable()
            assertTrue(pair.hasBytes())
        } finally {
            pair.close()
        }
    }

    private inline fun withWatcher(test: (Poller, SocketPair, SocketPair) -> Unit) {
        val poller = Poller()
        val readable = SocketPair()
        val quiet = SocketPair()
        try {
            test(poller, readable, quiet)
        } finally {
            readable.close()
            quiet.close()
            poller.close()
        }
    }

    private inline fun elapsedMs(action: () -> Unit) = TimeSource.Monotonic.markNow().let { start ->
        action()
        start.elapsedNow()
    }

    private companion object {
        const val RETRIES = 20
        const val PAUSE_MS = 50
    }
}
