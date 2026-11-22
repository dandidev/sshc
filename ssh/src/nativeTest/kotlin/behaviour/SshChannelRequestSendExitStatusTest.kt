@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_OK
import libssh.ssh_channel_close
import libssh.ssh_channel_request_send_exit_status
import libssh.ssh_channel_send_eof
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val STATUS = 3

/** What `ssh_channel_request_send_exit_status` does, measured with libssh 0.12.2: the client gets the exit status, also when the EOF and the close follow at once, as in a quit. */
class SshChannelRequestSendExitStatusTest {
    @Test
    fun `returns SSH_OK`() = withLoggedInRoom(1) { room ->
        assertEquals(SSH_OK, ssh_channel_request_send_exit_status(room.sessions[0].channel, STATUS))
    }

    @Test
    fun `gives the client no status before it is sent`() = withLoggedInRoom(1) { room ->
        assertNull(room.clients[0].exitStatusOrNull(waitMs = 100))
    }

    @Test
    fun `gives the client the status once the EOF follows`() = withLoggedInRoom(1) { room ->
        ssh_channel_request_send_exit_status(room.sessions[0].channel, STATUS)
        ssh_channel_send_eof(room.sessions[0].channel)
        assertEquals(STATUS, room.clients[0].exitStatusOrNull())
    }

    @Test
    fun `gives the client the status when the EOF and the close follow at once`() = withLoggedInRoom(1) { room ->
        val channel = room.sessions[0].channel
        ssh_channel_request_send_exit_status(channel, STATUS)
        ssh_channel_send_eof(channel)
        ssh_channel_close(channel)
        assertEquals(STATUS, room.clients[0].exitStatusOrNull())
    }
}
