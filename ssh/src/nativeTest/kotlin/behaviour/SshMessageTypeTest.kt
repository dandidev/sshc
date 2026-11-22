@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_REQUEST_AUTH
import libssh.SSH_REQUEST_CHANNEL
import libssh.SSH_REQUEST_CHANNEL_OPEN
import libssh.SSH_REQUEST_SERVICE
import libssh.ssh_message_free
import libssh.ssh_message_type
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `ssh_message_type` says of each request of a login, measured with libssh 0.12.2: how the program tells an authentication from a channel. */
class SshMessageTypeTest {
    @Test
    fun `is a service request for the very first request of a client`() = withManualLogin { login ->
        val request = login.nextRequest()
        assertEquals(SSH_REQUEST_SERVICE.toInt(), ssh_message_type(request))
        ssh_message_free(request)
    }

    @Test
    fun `is an authentication request for a public key login`() = withManualLogin { login ->
        val request = login.firstAuthRequest()
        assertEquals(SSH_REQUEST_AUTH.toInt(), ssh_message_type(request))
        ssh_message_free(request)
    }

    @Test
    fun `is a request to open a channel for a client that opens a session`() = withManualLogin { login ->
        val request = login.requestToOpenChannel()
        assertEquals(SSH_REQUEST_CHANNEL_OPEN.toInt(), ssh_message_type(request))
        ssh_message_free(request)
    }

    @Test
    fun `is a channel request for a client that asks for a shell`() = withManualLogin { login ->
        val request = login.requestForShell()
        assertEquals(SSH_REQUEST_CHANNEL.toInt(), ssh_message_type(request))
        ssh_message_free(request)
    }
}
