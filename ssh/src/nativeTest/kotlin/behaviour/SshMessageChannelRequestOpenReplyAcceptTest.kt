@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_CHANNEL_REQUEST_SHELL
import libssh.ssh_message_channel_request_open_reply_accept
import libssh.ssh_message_free
import libssh.ssh_message_subtype
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** What `ssh_message_channel_request_open_reply_accept` does, measured with libssh 0.12.2: it gives the channel the program writes to, and the client then asks for a shell. */
class SshMessageChannelRequestOpenReplyAcceptTest {
    @Test
    fun `returns the channel`() = withManualLogin { login ->
        val opening = login.requestToOpenChannel()
        assertNotNull(ssh_message_channel_request_open_reply_accept(opening))
        ssh_message_free(opening)
    }

    @Test
    fun `makes the client ask for a shell`() = withManualLogin { login ->
        val shell = login.requestForShell()
        assertEquals(SSH_CHANNEL_REQUEST_SHELL.toInt(), ssh_message_subtype(shell))
        ssh_message_free(shell)
    }
}
