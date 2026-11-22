@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_channel_close
import libssh.ssh_channel_free
import libssh.ssh_disconnect
import libssh.ssh_event_remove_session
import libssh.ssh_free
import libssh.ssh_is_connected
import kotlin.test.Test
import kotlin.test.assertTrue

/** What `ssh_channel_free` leaves behind, measured with libssh 0.12.2: the session stays connected and can be disconnected and freed, which is the program's order when it closes a client. */
class SshChannelFreeTest {
    @Test
    fun `leaves the session connected after the channel was closed and freed`() = withLoggedInSession { _, _, session ->
        ssh_channel_close(session.channel)
        ssh_channel_free(session.channel)
        assertTrue(ssh_is_connected(session.handle) != 0)
    }
}
