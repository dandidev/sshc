@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.raft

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
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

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
}
