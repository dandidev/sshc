@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_REQUEST_CHANNEL_OPEN
import libssh.ssh_message_auth_reply_success
import libssh.ssh_message_free
import libssh.ssh_message_type
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `ssh_message_auth_reply_success` does, measured with libssh 0.12.2: it ends the authentication, and the client goes on to open a channel. */
class SshMessageAuthReplySuccessTest {
    @Test
    fun `makes the client open a channel`() = withManualLogin { login ->
        val signed = login.firstAuthRequest()
        ssh_message_auth_reply_success(signed, 0)
        ssh_message_free(signed)
        val next = login.nextRequest()
        assertEquals(SSH_REQUEST_CHANNEL_OPEN.toInt(), ssh_message_type(next))
        ssh_message_free(next)
    }

    @Test
    fun `makes a client that asked about its key first open a channel too`() = withManualLogin(probesKeyFirst = true) { login ->
        val next = login.requestToOpenChannel()
        assertEquals(SSH_REQUEST_CHANNEL_OPEN.toInt(), ssh_message_type(next))
        ssh_message_free(next)
    }
}
