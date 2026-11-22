@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_OK
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What `ssh_set_channel_callbacks` makes libssh do, measured with libssh 0.12.2: the callbacks run inside
 * `ssh_event_dopoll`, in the order the client's input came, and the struct needs its size filled in by hand.
 */
class SshSetChannelCallbacksTest {
    @Test
    fun `returns SSH_OK for a struct with its size filled in`() = withLoggedInRoom(1) { room ->
        withRecorder { recorder -> assertEquals(SSH_OK, recorder.install(room.sessions[0].channel)) }
    }

    @Test
    fun `ignores the callbacks of a struct whose size is not filled in`() = withLoggedInRoom(1) { room ->
        withRecorder { recorder ->
            recorder.install(room.sessions[0].channel, size = 0)
            room.clients[0].send("hello\n")
            room.poll()
            room.poll()
            assertEquals(emptyList(), recorder.events)
        }
    }

    @Test
    fun `runs the window callback with the whole window once the poll runs`() = withLoggedInRoom(1) { room ->
        withRecorder { recorder ->
            recorder.install(room.sessions[0].channel)
            room.poll()
            val window = recorder.events.single { it.startsWith("window:") }.removePrefix("window:").toLong()
            assertTrue(window > 0, "the window was $window")
        }
    }

    @Test
    fun `runs the data callback with what the client sent during the poll`() = withLoggedInRoom(1) { room ->
        withRecorder { recorder ->
            recorder.install(room.sessions[0].channel)
            room.clients[0].send("hello\n")
            room.poll()
            assertTrue("data:hello\n" in recorder.events, recorder.events.toString())
        }
    }

    @Test
    fun `runs the end of input callback when the client sends EOF`() = withLoggedInRoom(1) { room ->
        withRecorder { recorder ->
            recorder.install(room.sessions[0].channel)
            room.clients[0].sendEof()
            assertTrue(recorder.pollUntilSeen(room, "eof"), recorder.events.toString())
        }
    }

    @Test
    fun `runs the data callback before the end of input callback for bytes sent just before EOF`() = withLoggedInRoom(1) { room ->
        withRecorder { recorder ->
            recorder.install(room.sessions[0].channel)
            room.clients[0].send("bye\n")
            room.clients[0].sendEof()
            recorder.pollUntilSeen(room, "eof")
            val order = recorder.events.filter { it != "" && !it.startsWith("window:") }
            assertEquals(listOf("data:bye\n", "eof"), order)
        }
    }

    @Test
    fun `runs the close callback when the client closes the channel`() = withLoggedInRoom(1) { room ->
        withRecorder { recorder ->
            recorder.install(room.sessions[0].channel)
            room.clients[0].closeChannel()
            assertTrue(recorder.pollUntilSeen(room, "close"), recorder.events.toString())
        }
    }
}
