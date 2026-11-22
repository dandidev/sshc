@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_OK
import libssh.ssh_channel_send_eof
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What `ssh_channel_send_eof` does, measured with libssh 0.12.2: it ends the program's output to the client, as a quit does. */
class SshChannelSendEofTest {
    @Test
    fun `returns SSH_OK`() = withLoggedInRoom(1) { room ->
        assertEquals(SSH_OK, ssh_channel_send_eof(room.sessions[0].channel))
    }

    @Test
    fun `tells the client that the output has ended and not before`() = withLoggedInRoom(1) { room ->
        assertFalse(room.clients[0].hasServerEnded(waitMs = 100), "ended before the EOF")
        ssh_channel_send_eof(room.sessions[0].channel)
        assertTrue(room.clients[0].hasServerEnded())
    }
}
