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

/** What `ssh_event_remove_session` does, measured with libssh 0.12.2: the poll no longer serves the session, which the program relies on when it closes one. */
class SshEventRemoveSessionTest {
    @Test
    fun `returns SSH_OK for a session in the event`() = withLoggedInSession { _, _, session ->
        val event = ssh_event_new() ?: error("ssh_event_new failed")
        ssh_event_add_session(event, session.handle)
        assertEquals(SSH_OK, ssh_event_remove_session(event, session.handle))
        ssh_event_free(event)
    }

    @Test
    fun `stops the poll from serving the session`() = withLoggedInSession { _, client, session ->
        val event = ssh_event_new() ?: error("ssh_event_new failed")
        ssh_event_add_session(event, session.handle)
        ssh_event_remove_session(event, session.handle)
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
