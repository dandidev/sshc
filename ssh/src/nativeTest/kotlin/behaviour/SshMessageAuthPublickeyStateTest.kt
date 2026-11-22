@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_PUBLICKEY_STATE_NONE
import libssh.SSH_PUBLICKEY_STATE_VALID
import libssh.ssh_message_auth_publickey_state
import libssh.ssh_message_auth_reply_pk_ok_simple
import libssh.ssh_message_free
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `ssh_message_auth_publickey_state` says, measured with libssh 0.12.2: the program trusts a key only in the state libssh has checked a signature for. */
class SshMessageAuthPublickeyStateTest {
    @Test
    fun `is valid on a request that carries a signature that holds`() = withManualLogin { login ->
        val request = login.firstAuthRequest()
        assertEquals(SSH_PUBLICKEY_STATE_VALID, ssh_message_auth_publickey_state(request))
        ssh_message_free(request)
    }

    @Test
    fun `is none on the request that only asks whether the key would do`() = withManualLogin(probesKeyFirst = true) { login ->
        val probe = login.firstAuthRequest()
        assertEquals(SSH_PUBLICKEY_STATE_NONE, ssh_message_auth_publickey_state(probe))
        ssh_message_free(probe)
    }

    @Test
    fun `is valid on the signed request that follows the answer to the probe`() = withManualLogin(probesKeyFirst = true) { login ->
        val probe = login.firstAuthRequest()
        ssh_message_auth_reply_pk_ok_simple(probe)
        ssh_message_free(probe)
        val signed = login.nextRequest()
        assertEquals(SSH_PUBLICKEY_STATE_VALID, ssh_message_auth_publickey_state(signed))
        ssh_message_free(signed)
    }
}
