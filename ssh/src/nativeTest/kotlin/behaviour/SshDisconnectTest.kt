@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_disconnect
import libssh.ssh_is_connected
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What `ssh_disconnect` does, measured with libssh 0.12.2: the program calls it on every session before it frees it, whatever state the session is in. */
class SshDisconnectTest {
    @Test
    fun `closes the socket so that the peer sees the end`() {
        val server = LoopbackServer()
        val client = TcpProbe.startConnecting(server.port)
        try {
            val session = server.acceptProbe()
            assertFalse(TcpProbe.hasEnded(client, waitMs = 100), "ended before the disconnect")
            ssh_disconnect(session)
            assertTrue(TcpProbe.hasEnded(client))
            server.freeSession(session)
        } finally {
            TcpProbe.close(client)
            server.close()
        }
    }

    @Test
    fun `makes a session that has logged in no longer connected`() = withLoggedInRoom(1) { room ->
        assertTrue(room.isConnected(0))
        ssh_disconnect(room.sessions[0].handle)
        assertFalse(room.isConnected(0))
    }

    @Test
    fun `can be called again on a session that is already disconnected`() = withLoggedInRoom(1) { room ->
        ssh_disconnect(room.sessions[0].handle)
        ssh_disconnect(room.sessions[0].handle)
        assertEquals(0, ssh_is_connected(room.sessions[0].handle))
    }

    @Test
    fun `can be called on a session a poll has failed after a reset`() = withLoggedInRoom(2) { room ->
        room.clients[0].reset()
        room.poll()
        ssh_disconnect(room.sessions[0].handle)
        assertFalse(room.isConnected(0))
    }
}
