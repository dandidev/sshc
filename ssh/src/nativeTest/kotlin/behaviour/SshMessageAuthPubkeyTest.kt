@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_message_auth_pubkey
import libssh.ssh_message_free
import kotlin.test.Test
import kotlin.test.assertNotNull

/** What `ssh_message_auth_pubkey` gives, measured with libssh 0.12.2: the key the client offers, which is the identity of a user. */
class SshMessageAuthPubkeyTest {
    @Test
    fun `gives the key on a signed request`() = withManualLogin { login ->
        val request = login.firstAuthRequest()
        assertNotNull(ssh_message_auth_pubkey(request))
        ssh_message_free(request)
    }

    @Test
    fun `gives the key on the request that only asks whether the key would do`() = withManualLogin(probesKeyFirst = true) { login ->
        val probe = login.firstAuthRequest()
        assertNotNull(ssh_message_auth_pubkey(probe))
        ssh_message_free(probe)
    }
}
