@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_ERROR
import libssh.SSH_REQUEST_AUTH
import libssh.ssh_message_free
import libssh.ssh_message_get
import libssh.ssh_message_reply_default
import libssh.ssh_message_type
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** What `ssh_message_reply_default` does, measured with libssh 0.12.2: it accepts the first service request and refuses what else the program does not handle. */
class SshMessageReplyDefaultTest {
    @Test
    fun `accepts the request for the authentication service and the client goes on to authenticate`() = withManualLogin { login ->
        val next = login.firstAuthRequest()
        assertEquals(SSH_REQUEST_AUTH.toInt(), ssh_message_type(next))
        ssh_message_free(next)
    }

    @Test
    fun `refuses a request for a pty`() = withLoggedInRoom(1) { room ->
        room.clients[0].askForPtyOrNull()
        val start = TimeSource.Monotonic.markNow()
        var request = ssh_message_get(room.sessions[0].handle)
        while (request == null && start.elapsedNow() < 5.seconds) {
            room.poll(timeoutMs = 20)
            request = ssh_message_get(room.sessions[0].handle)
        }
        ssh_message_reply_default(checkNotNull(request) { "the request for a pty did not come" })
        ssh_message_free(request)
        var answer: Int? = null
        while (answer == null && start.elapsedNow() < 5.seconds) {
            room.poll(timeoutMs = 20)
            answer = room.clients[0].askForPtyOrNull()
        }
        assertEquals(SSH_ERROR, answer)
    }
}
