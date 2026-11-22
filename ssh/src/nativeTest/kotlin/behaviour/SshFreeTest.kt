@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_free
import libssh.ssh_new
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What `ssh_free` does to a session, measured with libssh 0.12.2: it closes the socket, which is how the program ends a connection. */
class SshFreeTest {
    @Test
    fun `frees a session that was never connected`() {
        ssh_free(ssh_new())
    }

    @Test
    fun `closes the socket of an accepted session so that the peer sees the end`() {
        val server = LoopbackServer()
        val client = TcpProbe.startConnecting(server.port)
        try {
            val session = server.acceptProbe()
            assertFalse(TcpProbe.hasEnded(client, waitMs = 100), "ended before the session was freed")
            server.freeSession(session)
            assertTrue(TcpProbe.hasEnded(client))
        } finally {
            TcpProbe.close(client)
            server.close()
        }
    }

    @Test
    fun `frees a session whose key exchange is done`() {
        val server = LoopbackServer()
        val client = RawClient(server.port)
        try {
            server.freeSession(server.keyExchanged(client))
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `frees a session that a poll has failed after its peer reset`() = withLoggedInRoom(2) { room ->
        room.clients[0].reset()
        room.poll()
        assertFalse(room.isConnected(0))
    }
}
