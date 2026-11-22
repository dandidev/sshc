@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import libssh.ssh_message
import libssh.ssh_message_free
import libssh.ssh_message_get
import libssh.ssh_session
import libssh.ssh_set_message_callback
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// libssh's header has no name for it: a message callback returns 0 for "handled", and anything else lets libssh keep the message.
private const val MESSAGE_HANDLED = 0

private val handleWithoutReply = staticCFunction { _: ssh_session?, _: ssh_message?, _: COpaquePointer? -> MESSAGE_HANDLED }

/**
 * What `ssh_set_message_callback` does after a login, measured with libssh 0.12.2: without it libssh keeps every
 * later request until someone takes it, and with a callback that returns "handled" it keeps none and answers none.
 */
class SshSetMessageCallbackTest {
    @Test
    fun `leaves a later request waiting for ssh_message_get when there is no callback`() = withLoggedInRoom(1) { room ->
        room.clients[0].askForPtyOrNull()
        room.poll(timeoutMs = 500)
        val request = ssh_message_get(room.sessions[0].handle)
        assertNotNull(request)
        ssh_message_free(request)
    }

    @Test
    fun `keeps no later request for ssh_message_get when the callback handles it`() = withLoggedInRoom(1) { room ->
        ssh_set_message_callback(room.sessions[0].handle, handleWithoutReply, null)
        room.clients[0].askForPtyOrNull()
        room.poll(timeoutMs = 500)
        assertNull(ssh_message_get(room.sessions[0].handle))
    }

    @Test
    fun `answers nothing for a request the callback handles`() = withLoggedInRoom(1) { room ->
        ssh_set_message_callback(room.sessions[0].handle, handleWithoutReply, null)
        room.clients[0].askForPtyOrNull()
        repeat(ROUNDS) {
            room.poll(timeoutMs = 50)
            assertNull(room.clients[0].askForPtyOrNull(), "the client got an answer")
        }
    }

    private companion object {
        const val ROUNDS = 10
    }
}
