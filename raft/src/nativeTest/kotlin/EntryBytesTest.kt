package io.github.dandidev.sshc.raft

import io.github.dandidev.sshc.raft.internal.ByteReader
import io.github.dandidev.sshc.raft.internal.ByteWriter
import io.github.dandidev.sshc.raft.internal.DamagedBytes
import io.github.dandidev.sshc.raft.internal.entry
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** One entry as bytes, which the log files on disk hold, so its form never changes. */
class EntryBytesTest {
    private fun bytesOf(entry: LogEntry) = ByteWriter().apply { entry(entry) }.toByteArray()

    @Test
    fun `an entry is its term then the code of its kind then its bytes`() {
        val term = byteArrayOf(3, 0, 0, 0, 0, 0, 0, 0)
        val body = byteArrayOf(1, 0, 0, 0, 9)
        assertContentEquals(term + 0 + body, bytesOf(LogEntry(3, EntryKind.COMMAND, byteArrayOf(9))))
        assertContentEquals(term + 1 + body, bytesOf(LogEntry(3, EntryKind.CONFIGURATION, byteArrayOf(9))))
        assertContentEquals(term + 2 + body, bytesOf(LogEntry(3, EntryKind.BARRIER, byteArrayOf(9))))
    }

    @Test
    fun `every kind is read back as it was written`() {
        for (kind in EntryKind.entries) {
            val entry = LogEntry(7, kind, byteArrayOf(1, 2))
            assertEquals(entry, ByteReader(bytesOf(entry)).entry())
        }
    }

    @Test
    fun `a kind with no code or a term below 0 is damaged`() {
        val unknownKind = byteArrayOf(3, 0, 0, 0, 0, 0, 0, 0, 3, 0, 0, 0, 0)
        assertFailsWith<DamagedBytes> { ByteReader(unknownKind).entry() }
        val negativeTerm = byteArrayOf(-1, -1, -1, -1, -1, -1, -1, -1, 0, 0, 0, 0, 0)
        assertFailsWith<DamagedBytes> { ByteReader(negativeTerm).entry() }
    }
}
