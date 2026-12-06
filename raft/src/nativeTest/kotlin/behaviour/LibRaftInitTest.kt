@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.raft.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import libraft.raft
import libraft.raft_init
import platform.posix.memset
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `raft_init` does, the first call the module makes. */
class LibRaftInitTest {
    @Test
    fun `a server is initialised with no io and no state machine`() {
        val server = nativeHeap.alloc<raft>()
        memset(server.ptr, 0, sizeOf<raft>().convert())
        assertEquals(0, raft_init(server.ptr, null, null, 1u, "1"))
    }
}
