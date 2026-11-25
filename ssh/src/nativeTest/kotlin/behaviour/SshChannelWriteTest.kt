@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import libssh.SSH_CLOSED_ERROR
import libssh.ssh_event_remove_session
import libssh.ssh_get_fd
import libssh.ssh_get_status
import platform.posix.EAGAIN
import platform.posix.F_GETFD
import platform.posix.MSG_DONTWAIT
import platform.posix.MSG_PEEK
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.recv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val LINE_BYTES = 16 // what the lines these tests write come to

/**
 * What `ssh_channel_write` does on a logged-in session, measured with libssh 0.12.2. The write runs libssh's poll on
 * the whole `ssh_event` the session is in. When another session's connection has ended and no `ssh_event_dopoll`
 * has read that yet, the first session written to twice (a session no poll has covered since it joined: once) is
 * failed by it: the write returns -1, and from then on the session is dead to libssh while its connection lives.
 * The program takes a -1 for a channel that failed and ends the visit as a lost connection with no error text,
 * and it writes a joining user's welcome and history in several writes: this is the cause of `Lost;...;no error`
 * in the log (`docs/architecture.md`, "What libssh tells of a lost connection"). A poll that reads the end first, or a session outside the event, is safe.
 */
class SshChannelWriteTest {
    // A room of three polled sessions and a fourth that has just joined the event, whose client 0 has then reset.
    private inline fun withEndWaiting(polledSinceJoin: Boolean, test: (room: LoggedInRoom, joined: Int) -> Unit) = withLoggedInRoom(3) { room ->
        repeat(3) { room.poll(timeoutMs = 10) }
        val joined = room.joinLater()
        if (polledSinceJoin) room.poll(timeoutMs = 0)
        room.clients[0].reset()
        test(room, joined)
    }

    @Test
    fun `writes all the bytes of a line to a logged-in session as often as it is asked when no session has ended`() = withLoggedInRoom(2) { room ->
        assertEquals(List(4) { LINE_BYTES }, List(4) { room.write(1) })
    }

    @Test
    fun `fails the first write of a session that no poll has covered since it joined the event when another session has ended`() =
        withEndWaiting(polledSinceJoin = false) { room, joined ->
            assertEquals(-1, room.write(joined))
        }

    @Test
    fun `lets the first write of a session that a poll has covered through and fails the second when another session has ended`() =
        withEndWaiting(polledSinceJoin = true) { room, joined ->
            assertEquals(listOf(LINE_BYTES, -1), List(2) { room.write(joined) })
        }

    @Test
    fun `does the same to a session that joined the event long before`() = withEndWaiting(polledSinceJoin = true) { room, _ ->
        assertEquals(listOf(LINE_BYTES, -1), List(2) { room.write(2) })
    }

    @Test
    fun `fails one session only and lets the others through`() = withEndWaiting(polledSinceJoin = true) { room, joined ->
        room.write(2)
        room.write(2)
        assertEquals(listOf(LINE_BYTES, LINE_BYTES, LINE_BYTES), listOf(room.write(1), room.write(joined), room.write(1)))
    }

    @Test
    fun `leaves such a session failing every write though libssh calls it connected and says no error`() =
        withEndWaiting(polledSinceJoin = true) { room, joined ->
            repeat(2) { room.write(joined) }
            assertEquals(-1, room.write(joined), "a write after the failed one")
            room.poll()
            assertEquals(-1, room.write(joined), "a write after a poll has read the other end")
            assertTrue(room.isConnected(joined), "ssh_is_connected")
            assertEquals("", room.errorOf(joined), "ssh_get_error")
            assertNotEquals(0, ssh_get_status(room.sessions[joined].handle) and SSH_CLOSED_ERROR, "ssh_get_status has the closed-with-error flag")
        }

    @Test
    fun `leaves the connection of such a session open in the kernel`() = withEndWaiting(polledSinceJoin = true) { room, joined ->
        val serverFd = ssh_get_fd(room.sessions[joined].handle)
        repeat(2) { room.write(joined) }
        assertNotEquals(-1, fcntl(serverFd, F_GETFD), "the server's socket is still open")
        val peeked = ByteArray(1).usePinned { recv(room.clients[joined].fd, it.addressOf(0), 1.convert(), MSG_PEEK or MSG_DONTWAIT) }
        assertEquals(-1L, peeked.toLong(), "the client sees no end: nothing to read, not a close")
        assertEquals(EAGAIN, errno, "it would wait for data")
    }

    @Test
    fun `fails no write when a poll has read the other end first`() = withEndWaiting(polledSinceJoin = false) { room, joined ->
        assertEquals(-1, room.poll(timeoutMs = 0), "the poll fails the session that ended")
        assertEquals(List(3) { LINE_BYTES }, List(3) { room.write(joined) })
        assertEquals(List(3) { LINE_BYTES }, List(3) { room.write(1) })
    }

    @Test
    fun `fails no write of a session that is outside the event when another has ended`() = withEndWaiting(polledSinceJoin = true) { room, joined ->
        ssh_event_remove_session(room.event, room.sessions[joined].handle)
        assertEquals(List(3) { LINE_BYTES }, List(3) { room.write(joined) })
    }
}
