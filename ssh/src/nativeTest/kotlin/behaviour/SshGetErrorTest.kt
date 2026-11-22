@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_AGAIN
import libssh.SSH_ERROR
import libssh.ssh_handle_key_exchange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import libssh.ssh_get_error
import kotlinx.cinterop.toKString

/** What `ssh_get_error` says of a session, measured with libssh 0.12.2: the reason the program logs for a failed key exchange, and nothing for a session that only a poll has failed. */
class SshGetErrorTest {
    @Test
    fun `is empty for a session that has had no error`() {
        val server = LoopbackServer()
        val client = RawClient(server.port)
        try {
            val session = server.keyExchanged(client)
            assertEquals("", ssh_get_error(session)?.toKString().orEmpty())
            server.freeSession(session)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `says why when the key exchange fails`() {
        val server = LoopbackServer()
        val client = TcpProbe.startConnecting(server.port)
        try {
            val session = server.acceptProbe()
            TcpProbe.send(client, "this is not an SSH client\r\n")
            val start = TimeSource.Monotonic.markNow()
            var result = SSH_AGAIN
            while (result == SSH_AGAIN && start.elapsedNow() < 5.seconds) result = ssh_handle_key_exchange(session)
            assertEquals(SSH_ERROR, result)
            assertTrue(ssh_get_error(session)?.toKString().orEmpty().isNotBlank())
            server.freeSession(session)
        } finally {
            TcpProbe.close(client)
            server.close()
        }
    }

    @Test
    fun `says the socket error for a session a poll has failed after a reset`() = withLoggedInRoom(2) { room ->
        room.clients[0].reset()
        room.poll()
        assertEquals(listOf(0), room.endedSessions())
        assertEquals("Socket error: Connection reset by peer", room.errorOf(0))
    }

    @Test
    fun `says something for a session a poll has failed after a shutdown`() = withLoggedInRoom(2) { room ->
        room.clients[0].vanish()
        room.poll()
        assertEquals(listOf(0), room.endedSessions())
        assertTrue(room.errorOf(0).isNotBlank(), "empty")
    }
}
