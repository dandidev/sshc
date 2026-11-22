@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_AGAIN
import libssh.ssh_event_add_fd
import libssh.ssh_event_dopoll
import libssh.ssh_event_free
import libssh.ssh_event_new
import libssh.ssh_event_remove_fd
import platform.posix.POLLIN
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What `ssh_event_dopoll` does with logged-in sessions in the event, measured with libssh 0.12.2: what it returns,
 * and which session it fails when a peer ends its connection. The program relies on the return code only to know
 * that something ended, and asks each session itself.
 */
class SshEventDopollTest {
    @Test
    fun `returns 0 when nothing happens within the timeout`() = withLoggedInRoom(2) { room ->
        assertEquals(0, room.poll(timeoutMs = 100))
    }

    @Test
    fun `returns -1 once when the peer of a watched session resets and 0 on the next call`() = withLoggedInRoom(2) { room ->
        room.clients[0].reset()
        assertEquals(-1, room.poll())
        assertEquals(0, room.poll())
    }

    @Test
    fun `returns -1 once when the peer of a watched session shuts its socket down`() = withLoggedInRoom(2) { room ->
        room.clients[0].vanish()
        assertEquals(-1, room.poll())
        assertEquals(0, room.poll())
    }

    @Test
    fun `fails the session whose peer reset and no other`() = withLoggedInRoom(2) { room ->
        room.clients[0].reset()
        room.poll()
        assertEquals(listOf(0), room.endedSessions())
    }

    @Test
    fun `fails the session whose peer shut down and no other`() = withLoggedInRoom(2) { room ->
        room.clients[0].vanish()
        room.poll()
        assertEquals(listOf(0), room.endedSessions())
    }

    @Test
    fun `fails one session for each call when several peers reset at once`() = withLoggedInRoom(6) { room ->
        repeat(3) { room.clients[it].reset() }
        for (expected in 1..3) {
            assertEquals(-1, room.poll(), "the poll number $expected")
            assertEquals(expected, room.endedSessions().size, "sessions ended after the poll number $expected")
        }
        assertEquals(listOf(0, 1, 2), room.endedSessions().sorted())
    }

    @Test
    fun `leaves a session whose peer has ended but that no poll has read yet connected with no error`() = withLoggedInRoom(4) { room ->
        repeat(3) { room.clients[it].reset() }
        room.poll()
        val notYetRead = (0..2).filter { room.isConnected(it) }
        assertEquals(2, notYetRead.size, "two of the three resets wait for their poll")
        assertTrue(notYetRead.all { room.errorOf(it).isEmpty() }, "they say nothing yet")
    }

    @Test
    fun `returns -1 for an event with nothing in it`() {
        val event = ssh_event_new()
        try {
            assertEquals(-1, ssh_event_dopoll(event, 100))
        } finally {
            ssh_event_free(event)
        }
    }

    @Test
    fun `returns SSH_AGAIN when only a quiet socket is watched and the timeout ends`() = withSocketPair { pair ->
        val event = ssh_event_new()
        ssh_event_add_fd(event, pair.watched, POLLIN.toShort(), ignoreReadable, null)
        try {
            assertEquals(SSH_AGAIN, ssh_event_dopoll(event, 100))
        } finally {
            ssh_event_remove_fd(event, pair.watched)
            ssh_event_free(event)
        }
    }
}
