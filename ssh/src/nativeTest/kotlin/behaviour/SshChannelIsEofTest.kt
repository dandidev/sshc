@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_channel_is_eof
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What `ssh_channel_is_eof` says, measured with libssh 0.12.2: whether the client has ended its input, which the program asks when the data callback is not the one to tell it. */
class SshChannelIsEofTest {
    @Test
    fun `is 0 while the client's input goes on`() = withLoggedInRoom(1) { room ->
        room.clients[0].send("hello\n")
        room.poll()
        assertEquals(0, ssh_channel_is_eof(room.sessions[0].channel))
    }

    @Test
    fun `is not 0 once the client has sent EOF and a poll has read it`() = withLoggedInRoom(1) { room ->
        room.clients[0].sendEof()
        room.poll()
        assertTrue(ssh_channel_is_eof(room.sessions[0].channel) != 0)
    }
}
