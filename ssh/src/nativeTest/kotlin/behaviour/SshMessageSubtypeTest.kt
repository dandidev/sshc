@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_AUTH_METHOD_PUBLICKEY
import libssh.SSH_CHANNEL_REQUEST_SHELL
import libssh.SSH_CHANNEL_SESSION
import libssh.ssh_message_free
import libssh.ssh_message_subtype
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `ssh_message_subtype` says of each request of a login, measured with libssh 0.12.2: the method of an authentication and the kind of a channel request. */
class SshMessageSubtypeTest {
    @Test
    fun `is public key for a public key login`() = withManualLogin { login ->
        val request = login.firstAuthRequest()
        assertEquals(SSH_AUTH_METHOD_PUBLICKEY.toInt(), ssh_message_subtype(request))
        ssh_message_free(request)
    }

    @Test
    fun `is a session for a client that opens a session channel`() = withManualLogin { login ->
        val request = login.requestToOpenChannel()
        assertEquals(SSH_CHANNEL_SESSION.toInt(), ssh_message_subtype(request))
        ssh_message_free(request)
    }

    @Test
    fun `is a shell for a client that asks for a shell`() = withManualLogin { login ->
        val request = login.requestForShell()
        assertEquals(SSH_CHANNEL_REQUEST_SHELL.toInt(), ssh_message_subtype(request))
        ssh_message_free(request)
    }
}
