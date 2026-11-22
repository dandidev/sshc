@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_AGAIN
import libssh.SSH_OK
import libssh.ssh_event_add_fd
import libssh.ssh_event_add_session
import libssh.ssh_event_dopoll
import libssh.ssh_event_free
import libssh.ssh_event_new
import libssh.ssh_event_remove_fd
import libssh.ssh_event_remove_session
import libssh.ssh_is_connected
import platform.posix.POLLIN
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What `ssh_event_add_session` does, measured with libssh 0.12.2: a session in the event is served by the poll, which is how the program learns that its peer has ended. */
class SshEventAddSessionTest {
    @Test
    fun `returns SSH_OK for a logged-in session`() = withLoggedInSession { _, _, session ->
        val event = ssh_event_new() ?: error("ssh_event_new failed")
        assertEquals(SSH_OK, ssh_event_add_session(event, session.handle))
        ssh_event_remove_session(event, session.handle)
        ssh_event_free(event)
    }

    @Test
    fun `makes the poll fail the session when its peer resets`() = withLoggedInSession { _, client, session ->
        val event = ssh_event_new() ?: error("ssh_event_new failed")
        ssh_event_add_session(event, session.handle)
        client.reset()
        assertEquals(-1, ssh_event_dopoll(event, POLL_MS))
        assertEquals(0, ssh_is_connected(session.handle))
        ssh_event_remove_session(event, session.handle)
        ssh_event_free(event)
    }

    @Test
    fun `leaves a session that is not in the event unserved by the poll`() = withLoggedInSession { _, client, session ->
        val event = ssh_event_new() ?: error("ssh_event_new failed")
        val quiet = SocketPair()
        ssh_event_add_fd(event, quiet.watched, POLLIN.toShort(), ignoreReadable, null)
        client.reset()
        assertEquals(SSH_AGAIN, ssh_event_dopoll(event, POLL_MS))
        ssh_event_remove_fd(event, quiet.watched)
        quiet.close()
        assertTrue(ssh_is_connected(session.handle) != 0)
        ssh_event_free(event)
    }

    private companion object {
        const val POLL_MS = 200
    }
}
