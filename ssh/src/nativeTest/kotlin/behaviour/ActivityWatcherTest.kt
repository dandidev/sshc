@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.internal.ActivityWatcher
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
 * What the program's `ActivityWatcher` gives its reactor, measured with libssh 0.12.2: a wait that ends when a
 * watched socket is readable, or a watched session has something to serve, or the time is up. It is the one place
 * the reactor waits, so these are the times the reactor sleeps for.
 */
class ActivityWatcherTest {
    @Test
    fun `returns at once for a watched socket that is readable`() = withWatcher { watcher, readable, _ ->
        watcher.watch(readable.watched)
        readable.makeReadable()
        assertTrue(elapsedMs { watcher.waitForActivity(TIMEOUT_MS * 5) } < SOON, "it waited")
    }

    @Test
    fun `waits out the timeout when everything watched is quiet`() = withWatcher { watcher, _, quiet ->
        watcher.watch(quiet.watched)
        assertTrue(elapsedMs { watcher.waitForActivity(TIMEOUT_MS) } >= NOT_BEFORE, "it returned early")
    }

    @Test
    fun `does not wait with timeout 0`() = withWatcher { watcher, _, quiet ->
        watcher.watch(quiet.watched)
        assertTrue(elapsedMs { watcher.waitForActivity(0) } < SOON, "it waited")
    }

    @Test
    fun `only wakes for a socket and leaves its bytes to be read`() = withWatcher { watcher, readable, _ ->
        watcher.watch(readable.watched)
        readable.makeReadable()
        watcher.waitForActivity(TIMEOUT_MS)
        assertTrue(readable.hasBytes(), "the watcher took the bytes")
    }

    @Test
    fun `stops waking for a socket that was taken out`() = withWatcher { watcher, readable, quiet ->
        watcher.watch(quiet.watched)
        watcher.watch(readable.watched)
        watcher.unwatch(readable.watched)
        readable.makeReadable()
        assertTrue(elapsedMs { watcher.waitForActivity(TIMEOUT_MS) } >= NOT_BEFORE, "it woke for the unwatched socket")
    }

    @Test
    fun `wakes and fails a watched session whose peer resets`() = withWatcher { watcher, _, _ ->
        withLoggedInSession { _, client, session ->
            watcher.watch(session.handle)
            client.reset()
            assertTrue(elapsedMs { watcher.waitForActivity(TIMEOUT_MS * 5) } < SOON, "it waited")
            assertEquals(0, ssh_is_connected(session.handle))
            watcher.unwatch(session.handle)
        }
    }

    @Test
    fun `leaves a session that was taken out alone when its peer resets`() = withWatcher { watcher, _, quiet ->
        watcher.watch(quiet.watched)
        withLoggedInSession { _, client, session ->
            watcher.watch(session.handle)
            watcher.unwatch(session.handle)
            client.reset()
            assertTrue(elapsedMs { watcher.waitForActivity(TIMEOUT_MS) } >= NOT_BEFORE, "it woke")
            assertTrue(ssh_is_connected(session.handle) != 0)
        }
    }

    @Test
    fun `runs the callbacks of a watched session while it waits`() = withWatcher { watcher, _, _ ->
        withLoggedInSession { _, client, session ->
            withRecorder { recorder ->
                recorder.install(session.channel)
                watcher.watch(session.handle)
                client.send("hello\n")
                repeat(RETRIES) { if ("data:hello\n" !in recorder.events) watcher.waitForActivity(PAUSE_MS) }
                assertTrue("data:hello\n" in recorder.events, recorder.events.toString())
                watcher.unwatch(session.handle)
            }
        }
    }

    @Test
    fun `leaves a socket usable after it was taken out and the watcher closed`() {
        val watcher = ActivityWatcher()
        val pair = SocketPair()
        try {
            watcher.watch(pair.watched)
            watcher.unwatch(pair.watched)
            watcher.close()
            pair.makeReadable()
            assertTrue(pair.hasBytes())
        } finally {
            pair.close()
        }
    }

    private inline fun withWatcher(test: (ActivityWatcher, SocketPair, SocketPair) -> Unit) {
        val watcher = ActivityWatcher()
        val readable = SocketPair()
        val quiet = SocketPair()
        try {
            test(watcher, readable, quiet)
        } finally {
            readable.close()
            quiet.close()
            watcher.close()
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
