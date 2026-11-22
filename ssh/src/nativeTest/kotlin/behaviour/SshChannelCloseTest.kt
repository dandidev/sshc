@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_OK
import libssh.ssh_channel_close
import libssh.ssh_is_connected
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What `ssh_channel_close` does, measured with libssh 0.12.2: the client sees the channel closed, the session stays connected, and a second call is harmless. */
class SshChannelCloseTest {
    @Test
    fun `returns SSH_OK`() = withLoggedInRoom(1) { room ->
        assertEquals(SSH_OK, ssh_channel_close(room.sessions[0].channel))
    }

    @Test
    fun `makes the client see the channel closed and not before`() = withLoggedInRoom(1) { room ->
        assertFalse(room.clients[0].isChannelClosed(waitMs = 100), "closed before the close")
        ssh_channel_close(room.sessions[0].channel)
        assertTrue(room.clients[0].isChannelClosed())
    }

    @Test
    fun `leaves the session connected`() = withLoggedInRoom(1) { room ->
        ssh_channel_close(room.sessions[0].channel)
        assertTrue(ssh_is_connected(room.sessions[0].handle) != 0)
    }

    @Test
    fun `can be called again on a closed channel`() = withLoggedInRoom(1) { room ->
        ssh_channel_close(room.sessions[0].channel)
        assertEquals(SSH_OK, ssh_channel_close(room.sessions[0].channel))
    }
}
