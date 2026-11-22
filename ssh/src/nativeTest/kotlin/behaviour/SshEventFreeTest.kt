@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_event_add_session
import libssh.ssh_event_free
import libssh.ssh_event_new
import libssh.ssh_event_remove_session
import libssh.ssh_is_connected
import kotlin.test.Test
import kotlin.test.assertTrue

/** What `ssh_event_free` leaves behind, measured with libssh 0.12.2: the event goes, and the sessions that were taken out of it first stay alive. */
class SshEventFreeTest {
    @Test
    fun `frees an event with nothing in it`() {
        ssh_event_free(ssh_event_new())
    }

    @Test
    fun `leaves the sessions that were taken out first connected`() = withLoggedInSession { _, _, session ->
        val event = ssh_event_new() ?: error("ssh_event_new failed")
        ssh_event_add_session(event, session.handle)
        ssh_event_remove_session(event, session.handle)
        ssh_event_free(event)
        assertTrue(ssh_is_connected(session.handle) != 0)
    }
}
