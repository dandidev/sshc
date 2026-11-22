@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_PUBLICKEY_STATE_VALID
import libssh.ssh_message_auth_publickey_state
import libssh.ssh_message_auth_reply_pk_ok_simple
import libssh.ssh_message_free
import libssh.ssh_message_get
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What `ssh_message_free` leaves of a login, measured with libssh 0.12.2: the program frees each request, answered or not, before it takes the next. */
class SshMessageFreeTest {
    @Test
    fun `lets the client go on after an answered request is freed`() = withManualLogin(probesKeyFirst = true) { login ->
        val probe = login.firstAuthRequest()
        ssh_message_auth_reply_pk_ok_simple(probe)
        ssh_message_free(probe)
        val signed = login.nextRequest()
        assertEquals(SSH_PUBLICKEY_STATE_VALID, ssh_message_auth_publickey_state(signed))
        ssh_message_free(signed)
    }

    @Test
    fun `leaves the client waiting when an unanswered request is freed`() = withManualLogin { login ->
        ssh_message_free(login.firstAuthRequest())
        repeat(WAITS) {
            login.client.step()
            assertNull(ssh_message_get(login.session))
            usleep(PAUSE_MICROSECONDS)
        }
    }

    private companion object {
        const val WAITS = 20
        const val PAUSE_MICROSECONDS = 1000u
    }
}
