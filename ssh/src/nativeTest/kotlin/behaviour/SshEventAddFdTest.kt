@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import libssh.SSH_OK
import libssh.ssh_event_add_fd
import libssh.ssh_event_dopoll
import libssh.ssh_event_free
import libssh.ssh_event_new
import libssh.ssh_event_remove_fd
import platform.posix.POLLIN
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private var calls = 0
private var lastFd = -1
private var lastEvents = 0

private val countCall = staticCFunction { fd: Int, events: Int, _: COpaquePointer? ->
    calls++
    lastFd = fd
    lastEvents = events
    0
}

/**
 * What `ssh_event_add_fd` does, measured with libssh 0.12.2: the callback runs inside `ssh_event_dopoll` for a
 * readable socket, with the socket and `POLLIN`, and runs again while the socket stays readable. This is how the
 * listener, the shutdown pipe and each login wake the reactor.
 */
class SshEventAddFdTest {
    @Test
    fun `returns SSH_OK`() = withWatched { event, pair ->
        assertEquals(SSH_OK, ssh_event_add_fd(event, pair.watched, POLLIN.toShort(), countCall, null))
        ssh_event_remove_fd(event, pair.watched)
    }

    @Test
    fun `runs the callback with the socket and POLLIN when the socket is readable`() = withWatched { event, pair ->
        ssh_event_add_fd(event, pair.watched, POLLIN.toShort(), countCall, null)
        pair.makeReadable()
        ssh_event_dopoll(event, POLL_MS)
        assertEquals(1, calls)
        assertEquals(pair.watched, lastFd)
        assertTrue(lastEvents and POLLIN != 0, "events $lastEvents")
        ssh_event_remove_fd(event, pair.watched)
    }

    @Test
    fun `does not run the callback while the socket is quiet`() = withWatched { event, pair ->
        ssh_event_add_fd(event, pair.watched, POLLIN.toShort(), countCall, null)
        ssh_event_dopoll(event, SHORT_POLL_MS)
        assertEquals(0, calls)
        ssh_event_remove_fd(event, pair.watched)
    }

    @Test
    fun `runs the callback again on the next poll while the socket stays readable`() = withWatched { event, pair ->
        ssh_event_add_fd(event, pair.watched, POLLIN.toShort(), countCall, null)
        pair.makeReadable()
        ssh_event_dopoll(event, POLL_MS)
        ssh_event_dopoll(event, POLL_MS)
        assertEquals(2, calls)
        ssh_event_remove_fd(event, pair.watched)
    }

    private inline fun withWatched(test: (libssh.ssh_event, SocketPair) -> Unit) {
        calls = 0
        lastFd = -1
        lastEvents = 0
        val event = ssh_event_new() ?: error("ssh_event_new failed")
        val pair = SocketPair()
        try {
            test(event, pair)
        } finally {
            pair.close()
            ssh_event_free(event)
        }
    }

    private companion object {
        const val POLL_MS = 200
        const val SHORT_POLL_MS = 100
    }
}
