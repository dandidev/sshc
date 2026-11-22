@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_message_channel_request_reply_success
import libssh.ssh_message_free
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** What `ssh_message_channel_request_reply_success` does, measured with libssh 0.12.2: it answers the shell request, and only then is the client logged in. */
class SshMessageChannelRequestReplySuccessTest {
    @Test
    fun `lets the client finish its login`() = withManualLogin { login ->
        val shell = login.requestForShell()
        assertFalse(login.client.isLoggedIn, "logged in before the shell request was answered")
        ssh_message_channel_request_reply_success(shell)
        ssh_message_free(shell)
        val start = TimeSource.Monotonic.markNow()
        while (!login.client.isLoggedIn && start.elapsedNow() < 5.seconds) {
            login.client.step()
            usleep(1000u)
        }
        assertTrue(login.client.isLoggedIn)
    }
}
