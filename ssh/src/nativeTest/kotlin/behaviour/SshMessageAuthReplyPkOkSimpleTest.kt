@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_PUBLICKEY_STATE_VALID
import libssh.ssh_message_auth_publickey_state
import libssh.ssh_message_auth_reply_pk_ok_simple
import libssh.ssh_message_free
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `ssh_message_auth_reply_pk_ok_simple` does, measured with libssh 0.12.2: it asks the client for a signature, and the client then sends it. */
class SshMessageAuthReplyPkOkSimpleTest {
    @Test
    fun `makes the client send the signed request`() = withManualLogin(probesKeyFirst = true) { login ->
        val probe = login.firstAuthRequest()
        ssh_message_auth_reply_pk_ok_simple(probe)
        ssh_message_free(probe)
        val next = login.nextRequest()
        assertEquals(SSH_PUBLICKEY_STATE_VALID, ssh_message_auth_publickey_state(next))
        ssh_message_free(next)
    }
}
