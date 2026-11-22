@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_REQUEST_AUTH
import libssh.SSH_REQUEST_SERVICE
import libssh.ssh_message_free
import libssh.ssh_message_get
import libssh.ssh_message_reply_default
import libssh.ssh_message_type
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What `ssh_message_get` gives on a non-blocking session, measured with libssh 0.12.2: the login's way of taking the client's requests one at a time. */
class SshMessageGetTest {
    @Test
    fun `returns null while the client has asked for nothing`() = withManualLogin { login ->
        assertNull(ssh_message_get(login.session))
    }

    @Test
    fun `returns the service request first and the authentication request after it`() = withManualLogin { login ->
        val service = login.nextRequest()
        assertEquals(SSH_REQUEST_SERVICE.toInt(), ssh_message_type(service))
        ssh_message_reply_default(service)
        ssh_message_free(service)
        val request = login.nextRequest()
        assertEquals(SSH_REQUEST_AUTH.toInt(), ssh_message_type(request))
        ssh_message_free(request)
    }

    @Test
    fun `returns null again while the request it gave is unanswered`() = withManualLogin { login ->
        val request = login.firstAuthRequest()
        repeat(WAITS) {
            login.client.step()
            assertNull(ssh_message_get(login.session))
            usleep(PAUSE_MICROSECONDS)
        }
        ssh_message_free(request)
    }

    @Test
    fun `returns null for a session whose peer has reset`() = withLoggedInRoom(2) { room ->
        room.clients[0].reset()
        room.poll()
        assertNull(ssh_message_get(room.sessions[0].handle))
    }

    private companion object {
        const val WAITS = 20
        const val PAUSE_MICROSECONDS = 1000u
    }
}
