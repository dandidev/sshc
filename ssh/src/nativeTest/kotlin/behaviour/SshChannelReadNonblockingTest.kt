@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import libssh.SSH_EOF
import libssh.ssh_channel_read_nonblocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

private const val BUFFER_BYTES = 64

/** What `ssh_channel_read_nonblocking` gives, measured with libssh 0.12.2: the bytes a client sent, taken without waiting, and an end that comes after them. */
class SshChannelReadNonblockingTest {
    @Test
    fun `returns the bytes the client sent`() = withLoggedInRoom(1) { room ->
        room.clients[0].send("hello\n")
        room.poll()
        val buffer = ByteArray(BUFFER_BYTES)
        val count = read(room, buffer)
        assertEquals("hello\n", buffer.decodeToString(endIndex = count))
    }

    @Test
    fun `returns 0 at once when nothing has been sent`() = withLoggedInRoom(1) { room ->
        val start = TimeSource.Monotonic.markNow()
        assertEquals(0, read(room, ByteArray(BUFFER_BYTES)))
        assertTrue(start.elapsedNow() < 500.milliseconds, "it waited ${start.elapsedNow()}")
    }

    @Test
    fun `returns the bytes sent just before EOF and the end after them`() = withLoggedInRoom(1) { room ->
        room.clients[0].send("bye\n")
        room.clients[0].sendEof()
        room.poll()
        val buffer = ByteArray(BUFFER_BYTES)
        val count = read(room, buffer)
        assertEquals("bye\n", buffer.decodeToString(endIndex = count))
        assertEquals(SSH_EOF, read(room, buffer))
    }

    private fun read(room: LoggedInRoom, buffer: ByteArray): Int =
        buffer.usePinned { ssh_channel_read_nonblocking(room.sessions[0].channel, it.addressOf(0), buffer.size.convert(), 0) }
}
