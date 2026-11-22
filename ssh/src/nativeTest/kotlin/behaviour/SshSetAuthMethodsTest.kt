@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_AUTH_METHOD_PASSWORD
import libssh.SSH_AUTH_METHOD_PUBLICKEY
import libssh.ssh_message_free
import libssh.ssh_message_get
import libssh.ssh_message_reply_default
import libssh.ssh_session
import libssh.ssh_set_auth_methods
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import platform.posix.usleep

/** What `ssh_set_auth_methods` decides, measured with libssh 0.12.2: the methods a client is told it may use, which for the program is public key only. */
class SshSetAuthMethodsTest {
    @Test
    fun `offers a client only public key when that is what was set`() =
        assertEquals(SSH_AUTH_METHOD_PUBLICKEY.toInt(), offeredAfterSetting(SSH_AUTH_METHOD_PUBLICKEY.toInt()))

    @Test
    fun `offers what was set and nothing else`() =
        assertEquals(SSH_AUTH_METHOD_PASSWORD.toInt(), offeredAfterSetting(SSH_AUTH_METHOD_PASSWORD.toInt()))

    private fun offeredAfterSetting(methods: Int): Int {
        val server = LoopbackServer()
        val client = RawClient(server.port)
        try {
            val session = server.keyExchanged(client)
            try {
                ssh_set_auth_methods(session, methods)
                val start = TimeSource.Monotonic.markNow()
                while (start.elapsedNow() < 5.seconds) {
                    answerWithDefault(session)
                    client.offeredAuthMethodsOrNull()?.let { return it }
                    usleep(1000u)
                }
                error("the server's answer did not come")
            } finally {
                server.freeSession(session)
            }
        } finally {
            client.close()
            server.close()
        }
    }

    private fun answerWithDefault(session: ssh_session) {
        val request = ssh_message_get(session) ?: return
        ssh_message_reply_default(request)
        ssh_message_free(request)
    }
}
