package io.github.dandidev.sshc.raft

import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.raft.internal.encodeRecord
import io.github.dandidev.sshc.raft.internal.encodeSnapshot
import io.github.dandidev.sshc.raft.internal.encodeState
import io.github.dandidev.sshc.raft.internal.logHeader
import kotlin.test.Test
import kotlin.test.assertEquals

/** The bytes of the files on disk, which a node reads back after it starts again, so their form never changes. */
class DiskFormatTest {
    @Test
    fun `the files on disk are written as the ones there already`() {
        val written = listOf(
            encodeState(term = 3, votedFor = NodeId(2)),
            logHeader(firstIndex = 5),
            encodeRecord(LogEntry(3, EntryKind.COMMAND, byteArrayOf(9, 8))),
            encodeSnapshot(Snapshot(7, 3, 1, byteArrayOf(1, 2), byteArrayOf(3, 4, 5))),
        )
        assertEquals(
            listOf(
                "54535253010000000300000000000000020000000000000087825566",
                "474c5253020000000500000000000000",
                "0f000000eefb7f54030000000000000000020000000908",
                "534e52530100000007000000000000000300000000000000010000000000000002000000010203000000030405" +
                    "9cbc94a9",
            ),
            written.map { it.toHexString() },
        )
    }
}
