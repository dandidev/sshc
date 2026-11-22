@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import libssh.ssh_message_auth_user
import libssh.ssh_message_free
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `ssh_message_auth_user` gives, measured with libssh 0.12.2: the user name the client logged in with, which the program reads from the signed request. */
class SshMessageAuthUserTest {
    @Test
    fun `is the user name of the client on a signed request`() = withManualLogin { login ->
        val request = login.firstAuthRequest()
        assertEquals(RawClient.USER, ssh_message_auth_user(request)?.toKString())
        ssh_message_free(request)
    }

    @Test
    fun `is the user name of the client on the request that only asks whether the key would do`() = withManualLogin(probesKeyFirst = true) { login ->
        val probe = login.firstAuthRequest()
        assertEquals(RawClient.USER, ssh_message_auth_user(probe)?.toKString())
        ssh_message_free(probe)
    }
}
