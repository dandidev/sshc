@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.raft

import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.raft.internal.readFileOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.O_RDWR
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.close
import platform.posix.ftruncate
import platform.posix.lseek
import platform.posix.open
import platform.posix.read
import platform.posix.write

private fun entry(term: Long, text: String, kind: EntryKind = EntryKind.COMMAND) = LogEntry(term, kind, text.encodeToByteArray())

/** The files of the Raft log: what is written is read back, and what the disk did to it is found out. */
class RaftStorageTest {
    private val directory = TempDirectory()
    private val storages = mutableListOf<RaftStorage>()
    private val slow = mutableListOf<Duration>()

    @AfterTest
    fun clean() {
        storages.forEach { it.close() }
        directory.delete()
    }

    private fun open(slowAfter: Duration = 1.hours): RaftStorage =
        RaftStorage.open("${directory.path}/node", slowAfter) { slow += it }.also { storages += it }

    private fun reopen(storage: RaftStorage): SavedState? {
        storage.close()
        return open().load()
    }

    private fun logFile() = "${directory.path}/node/log"

    // Changes the log file as the disk might have: cut to [length], or with [byte] written at [at].
    private fun cutLogTo(length: Long) {
        val fd = open(logFile(), O_RDWR)
        ftruncate(fd, length)
        close(fd)
    }

    private fun logSize(): Long {
        val fd = open(logFile(), O_RDWR)
        return lseek(fd, 0, SEEK_END).also { close(fd) }
    }

    private fun overwriteLogByte(at: Long, byte: Byte) {
        val fd = open(logFile(), O_RDWR)
        lseek(fd, at, SEEK_SET)
        byteArrayOf(byte).usePinned { write(fd, it.addressOf(0), 1.convert()) }
        close(fd)
    }

    private fun readLogByte(at: Long): Byte {
        val fd = open(logFile(), O_RDWR)
        lseek(fd, at, SEEK_SET)
        val value = byteArrayOf(0)
        value.usePinned { read(fd, it.addressOf(0), 1.convert()) }
        close(fd)
        return value[0]
    }

    @Test
    fun `an empty disk loads as nothing`() {
        assertNull(open().load())
    }

    @Test
    fun `what is written is loaded again in order with the term and the vote`() {
        val storage = open()
        storage.load()
        storage.write(TermAndVote(3, NodeId(2)), EntriesToPersist(1, listOf(entry(1, "a", EntryKind.CONFIGURATION), entry(2, "b"))))
        storage.write(null, EntriesToPersist(3, listOf(entry(3, "c"), entry(3, ""))))
        storage.write(TermAndVote(4, null), null)
        val saved = assertNotNull(reopen(storage))
        assertEquals(4L, saved.term)
        assertNull(saved.votedFor)
        assertEquals(listOf(entry(1, "a", EntryKind.CONFIGURATION), entry(2, "b"), entry(3, "c"), entry(3, "")), saved.entries)
    }

    @Test
    fun `writing from an earlier index replaces the entries from there on`() {
        val storage = open()
        storage.load()
        storage.write(TermAndVote(1, null), EntriesToPersist(1, listOf(entry(1, "a"), entry(1, "b"), entry(1, "c"))))
        storage.write(null, EntriesToPersist(2, listOf(entry(2, "x"))))
        storage.write(null, EntriesToPersist(3, listOf(entry(2, "y"))))
        assertEquals(listOf(entry(1, "a"), entry(2, "x"), entry(2, "y")), assertNotNull(reopen(storage)).entries)
    }

    @Test
    fun `entries that leave a gap in the log are refused`() {
        val storage = open()
        storage.load()
        storage.write(TermAndVote(1, null), EntriesToPersist(1, listOf(entry(1, "a"))))
        assertFailsWith<StorageException> { storage.write(null, EntriesToPersist(3, listOf(entry(1, "c")))) }
    }

    @Test
    fun `a last record that was cut short is cut off and the ones before it stay`() {
        val storage = open()
        storage.load()
        storage.write(TermAndVote(1, null), EntriesToPersist(1, listOf(entry(1, "first"), entry(1, "second"))))
        storage.close()
        cutLogTo(logSize() - 3)
        val reopened = open()
        assertEquals(listOf(entry(1, "first")), assertNotNull(reopened.load()).entries)
        reopened.write(null, EntriesToPersist(2, listOf(entry(1, "again"))))
        assertEquals(listOf(entry(1, "first"), entry(1, "again")), assertNotNull(reopen(reopened)).entries)
    }

    @Test
    fun `a last record whose bytes are damaged is cut off`() {
        val storage = open()
        storage.load()
        storage.write(TermAndVote(1, null), EntriesToPersist(1, listOf(entry(1, "first"), entry(1, "second"))))
        storage.close()
        val last = logSize() - 1
        overwriteLogByte(last, (readLogByte(last) + 1).toByte())
        assertEquals(listOf(entry(1, "first")), assertNotNull(open().load()).entries)
    }

    @Test
    fun `a record damaged in the middle stops the start`() {
        val storage = open()
        storage.load()
        storage.write(TermAndVote(1, null), EntriesToPersist(1, listOf(entry(1, "first"), entry(1, "second"))))
        storage.close()
        val inFirst = 8L + 8 + 4
        overwriteLogByte(inFirst, (readLogByte(inFirst) + 1).toByte())
        assertFailsWith<StorageException> { open().load() }
    }

    @Test
    fun `a log of another version stops the start`() {
        val storage = open()
        storage.load()
        storage.write(TermAndVote(1, null), EntriesToPersist(1, listOf(entry(1, "a"))))
        storage.close()
        overwriteLogByte(4, 9)
        assertFailsWith<StorageException> { open().load() }
    }

    @Test
    fun `a damaged state file stops the start`() {
        val storage = open()
        storage.load()
        storage.write(TermAndVote(1, NodeId(1)), null)
        storage.close()
        val path = "${directory.path}/node/state"
        val fd = open(path, O_RDWR)
        lseek(fd, 9, SEEK_SET)
        byteArrayOf(77).usePinned { write(fd, it.addressOf(0), 1.convert()) }
        close(fd)
        assertFailsWith<StorageException> { open().load() }
    }

    @Test
    fun `a log without a state file stops the start`() {
        val storage = open()
        storage.load()
        storage.write(null, EntriesToPersist(1, listOf(entry(1, "a"))))
        storage.close()
        assertFailsWith<StorageException> { open().load() }
    }

    @Test
    fun `a write that takes as long as the limit is told and goes on`() {
        val storage = open(slowAfter = Duration.ZERO)
        storage.load()
        storage.write(TermAndVote(1, null), null)
        assertEquals(1, slow.size)
        assertTrue(assertNotNull(reopen(storage)).term == 1L)
    }

    // A log of ten entries, from 1, with the term and the vote.
    private fun storageWithTenEntries(): RaftStorage = open().also { storage ->
        storage.load()
        storage.write(TermAndVote(2, null), EntriesToPersist(1, (1..10).map { entry(1, "e$it") }))
    }

    private fun snapshotAt(index: Long, state: String = "state $index") =
        Snapshot(index, term = 1, configurationIndex = 1, configuration = byteArrayOf(1, 2, 3), state = state.encodeToByteArray())

    private fun assertSnapshot(expected: Snapshot, actual: Snapshot?) {
        assertNotNull(actual)
        assertEquals(listOf(expected.index, expected.term, expected.configurationIndex), listOf(actual.index, actual.term, actual.configurationIndex))
        assertEquals(expected.configuration.toList(), actual.configuration.toList())
        assertEquals(expected.state.toList(), actual.state.toList())
    }

    private fun copyFile(from: String, to: String) {
        platform.posix.system("cp '$from' '$to'")
    }

    @Test
    fun `a snapshot is loaded with the log from where it was told to start`() {
        val storage = storageWithTenEntries()
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(8), logFrom = 6))
        val saved = assertNotNull(reopen(storage))
        assertSnapshot(snapshotAt(8), saved.snapshot)
        assertEquals(6L, saved.firstIndex)
        assertEquals((6..10).map { entry(1, "e$it") }, saved.entries)
        assertEquals(2L, saved.term)
    }

    @Test
    fun `entries written after a snapshot follow the kept ones and may replace them`() {
        val storage = storageWithTenEntries()
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(8), logFrom = 6))
        storage.write(null, EntriesToPersist(11, listOf(entry(2, "e11"))))
        storage.write(null, EntriesToPersist(9, listOf(entry(2, "new9"))))
        val saved = assertNotNull(reopen(storage))
        assertEquals(listOf(entry(1, "e6"), entry(1, "e7"), entry(1, "e8"), entry(2, "new9")), saved.entries)
    }

    @Test
    fun `entries from before the start of the log are refused`() {
        val storage = storageWithTenEntries()
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(8), logFrom = 6))
        assertFailsWith<StorageException> { storage.write(null, EntriesToPersist(5, listOf(entry(2, "x")))) }
    }

    @Test
    fun `a later snapshot replaces the one before and drops more of the log`() {
        val storage = storageWithTenEntries()
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(5), logFrom = 3))
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(9), logFrom = 8))
        val saved = assertNotNull(reopen(storage))
        assertSnapshot(snapshotAt(9), saved.snapshot)
        assertEquals(8L, saved.firstIndex)
        assertEquals((8..10).map { entry(1, "e$it") }, saved.entries)
    }

    @Test
    fun `a snapshot from past the end of the log leaves it empty to go on after the snapshot`() {
        val storage = storageWithTenEntries()
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(40), logFrom = 41))
        storage.write(null, EntriesToPersist(41, listOf(entry(3, "e41"))))
        val saved = assertNotNull(reopen(storage))
        assertSnapshot(snapshotAt(40), saved.snapshot)
        assertEquals(41L, saved.firstIndex)
        assertEquals(listOf(entry(3, "e41")), saved.entries)
    }

    @Test
    fun `a stop after the snapshot is written and before the log is cut loses nothing and goes on`() {
        val storage = storageWithTenEntries()
        copyFile(logFile(), "${directory.path}/whole-log")
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(8), logFrom = 6))
        storage.close()
        copyFile("${directory.path}/whole-log", logFile())
        val reopened = open()
        val saved = assertNotNull(reopened.load())
        assertSnapshot(snapshotAt(8), saved.snapshot)
        assertEquals(1L, saved.firstIndex)
        assertEquals((1..10).map { entry(1, "e$it") }, saved.entries)
        reopened.write(null, EntriesToPersist(11, listOf(entry(2, "e11"))))
        reopened.writeSnapshot(SnapshotToWrite(snapshotAt(10), logFrom = 9))
        val again = assertNotNull(reopen(reopened))
        assertEquals(9L, again.firstIndex)
        assertEquals(listOf(entry(1, "e9"), entry(1, "e10"), entry(2, "e11")), again.entries)
    }

    @Test
    fun `a snapshot file is written as the magic then the version then the snapshot then the checksum`() {
        storageWithTenEntries().writeSnapshot(SnapshotToWrite(snapshotAt(8), logFrom = 6))
        val int = { value: Int -> ByteArray(4) { (value shr (it * 8)).toByte() } }
        val long = { value: Long -> ByteArray(8) { (value shr (it * 8)).toByte() } }
        // The checksum is the CRC-32 of all before it, as Python's zlib.crc32 gives it.
        val expected = int(0x53524E53) + int(1) + long(8) + long(1) + long(1) +
            int(3) + byteArrayOf(1, 2, 3) + int(7) + "state 8".encodeToByteArray() + int(0x83bcb7f0.toInt())
        assertContentEquals(expected, readFileOrNull("${directory.path}/node/snapshot"))
    }

    @Test
    fun `a log file starts with the magic then the version then the index of its first entry`() {
        storageWithTenEntries().writeSnapshot(SnapshotToWrite(snapshotAt(8), logFrom = 6))
        val expected = byteArrayOf(0x47, 0x4C, 0x52, 0x53) + byteArrayOf(2, 0, 0, 0) + byteArrayOf(6, 0, 0, 0, 0, 0, 0, 0)
        assertContentEquals(expected, assertNotNull(readFileOrNull(logFile())).copyOf(expected.size))
    }

    @Test
    fun `a damaged snapshot file stops the start`() {
        val storage = storageWithTenEntries()
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(8), logFrom = 6))
        storage.close()
        val fd = open("${directory.path}/node/snapshot", O_RDWR)
        lseek(fd, 12, SEEK_SET)
        byteArrayOf(77).usePinned { write(fd, it.addressOf(0), 1.convert()) }
        close(fd)
        assertFailsWith<StorageException> { open().load() }
    }

    @Test
    fun `a log that starts after what the snapshot holds stops the start`() {
        val storage = storageWithTenEntries()
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(3), logFrom = 2))
        copyFile("${directory.path}/node/snapshot", "${directory.path}/older")
        storage.writeSnapshot(SnapshotToWrite(snapshotAt(9), logFrom = 8))
        storage.close()
        copyFile("${directory.path}/older", "${directory.path}/node/snapshot")
        assertFailsWith<StorageException> { open().load() }
    }

    @Test
    fun `a log written before snapshots existed is loaded from index 1`() {
        val storage = storageWithTenEntries()
        storage.close()
        // The header of the first version: the magic and the version, without the index of the first entry.
        val fd = open(logFile(), O_RDWR)
        val bytes = ByteArray(logSize().toInt())
        bytes.usePinned { read(fd, it.addressOf(0), bytes.size.convert()) }
        val oldHeader = bytes.copyOf(8).also { it[4] = 1 }
        val old = oldHeader + bytes.copyOfRange(16, bytes.size)
        ftruncate(fd, 0)
        lseek(fd, 0, SEEK_SET)
        old.usePinned { write(fd, it.addressOf(0), old.size.convert()) }
        close(fd)
        val saved = assertNotNull(open().load())
        assertEquals(1L, saved.firstIndex)
        assertEquals((1..10).map { entry(1, "e$it") }, saved.entries)
    }
}
