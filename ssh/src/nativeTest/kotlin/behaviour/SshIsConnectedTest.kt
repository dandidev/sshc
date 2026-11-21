package io.github.dandidev.sshc.ssh.behaviour

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What `ssh_is_connected` says of a logged-in session, measured with libssh 0.12.2, which is how the program tells that a client has ended. */
class SshIsConnectedTest {
    @Test
    fun `is true for a session that has logged in`() = withLoggedInRoom(1) { room ->
        assertTrue(room.isConnected(0))
    }

    @Test
    fun `stays true after the peer resets until a poll has read the end`() = withLoggedInRoom(1) { room ->
        room.clients[0].reset()
        assertTrue(room.isConnected(0))
    }

    @Test
    fun `is false for the session a poll has failed after a reset`() = withLoggedInRoom(2) { room ->
        room.clients[0].reset()
        room.poll()
        assertFalse(room.isConnected(0))
    }

    @Test
    fun `is false for the session a poll has failed after a shutdown`() = withLoggedInRoom(2) { room ->
        room.clients[0].vanish()
        room.poll()
        assertFalse(room.isConnected(0))
    }

    @Test
    fun `stays true for the other sessions when one fails`() = withLoggedInRoom(5) { room ->
        room.clients[0].reset()
        room.poll()
        assertEquals((1..4).toList(), (0..4).filter(room::isConnected))
    }
}
