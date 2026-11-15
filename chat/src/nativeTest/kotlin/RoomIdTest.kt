package io.github.dandidev.sshc.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** How a room is named: a private room by its two keys, whoever opens it. */
class RoomIdTest {
    @Test
    fun `a private room is the same whichever of the two opens it`() {
        assertEquals(RoomId.between("SHA256:alice", "SHA256:bob"), RoomId.between("SHA256:bob", "SHA256:alice"))
    }

    @Test
    fun `different pairs name different rooms`() {
        assertNotEquals(RoomId.between("SHA256:alice", "SHA256:bob"), RoomId.between("SHA256:alice", "SHA256:carol"))
    }
}
