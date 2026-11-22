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

private var calls = 0

private val countCall = staticCFunction { _: Int, _: Int, _: COpaquePointer? ->
    calls++
    0
}

/** What `ssh_event_remove_fd` does, measured with libssh 0.12.2: the login's socket stops waking the reactor when the session joins the event as a whole. */
class SshEventRemoveFdTest {
    @Test
    fun `returns SSH_OK for a socket that was added`() = withEvent { event, pair ->
        ssh_event_add_fd(event, pair.watched, POLLIN.toShort(), countCall, null)
        assertEquals(SSH_OK, ssh_event_remove_fd(event, pair.watched))
    }

    @Test
    fun `stops running the callback for a socket that is readable`() = withEvent { event, pair ->
        ssh_event_add_fd(event, pair.watched, POLLIN.toShort(), countCall, null)
        ssh_event_remove_fd(event, pair.watched)
        pair.makeReadable()
        ssh_event_dopoll(event, POLL_MS)
        assertEquals(0, calls)
    }

    private inline fun withEvent(test: (libssh.ssh_event, SocketPair) -> Unit) {
        calls = 0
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
        const val POLL_MS = 100
    }
}
