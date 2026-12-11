package io.github.dandidev.sshc.raft.internal

import io.github.dandidev.sshc.codec.ByteReader
import io.github.dandidev.sshc.codec.DamagedBytes
import io.github.dandidev.sshc.raft.EntriesToPersist
import io.github.dandidev.sshc.raft.LogEntry
import io.github.dandidev.sshc.raft.RaftStorage
import io.github.dandidev.sshc.raft.SavedState
import io.github.dandidev.sshc.raft.SnapshotToWrite
import io.github.dandidev.sshc.raft.StorageException
import io.github.dandidev.sshc.raft.TermAndVote
import kotlin.time.Duration
import kotlin.time.TimeSource

private const val STATE_FILE = "state"
private const val LOG_FILE = "log"
private const val SNAPSHOT_FILE = "snapshot"
private const val MAX_RECORD_BYTES = 64 * 1024 * 1024

/**
 * The Raft log in a directory: the term and the vote in one small file that is replaced whole, the last snapshot in
 * another, and the entries in a file that is only appended to, a record each with its checksum, after a header that
 * says the index of the first; a snapshot drops the entries before it by writing the rest to a new file that takes the
 * old one's place. A write is on the disk when it returns, and one that took over [slowAfter] is told to
 * [onSlowWrite]. Reactor thread only.
 */
internal class DiskStorage(
    private val directory: String,
    private val slowAfter: Duration,
    private val onSlowWrite: (Duration) -> Unit,
) : RaftStorage {
    private var log: PosixFile? = null

    // The index of the log file's first entry, and where each entry's record starts; entry n is at offsets[n - firstIndex].
    private var firstIndex = 1L
    private val offsets = ArrayList<Long>()

    override fun load(): SavedState? {
        makeDirectory(directory)
        val state = readFileOrNull("$directory/$STATE_FILE")?.let {
            decodeStateOrNull(it) ?: throw StorageException("the state file is damaged: $directory")
        }
        val snapshot = readFileOrNull("$directory/$SNAPSHOT_FILE")?.let {
            decodeSnapshotOrNull(it) ?: throw StorageException("the snapshot file is damaged: $directory")
        }
        val entries = loadLog()
        if (state == null) {
            if (entries.isNotEmpty() || snapshot != null) throw StorageException("there is a log but no state file: $directory")
            return null
        }
        val isGap = if (snapshot == null) firstIndex != 1L else firstIndex > snapshot.index + 1
        if (isGap) throw StorageException("the log starts at $firstIndex, which leaves a gap after the snapshot: $directory")
        return SavedState(state.term, state.votedFor, entries, firstIndex, snapshot)
    }

    override fun write(termAndVote: TermAndVote?, entries: EntriesToPersist?) = timed {
        termAndVote?.let { replaceFile(directory, STATE_FILE, encodeState(it.term, it.votedFor)) }
        entries?.let { append(it) }
    }

    // The snapshot first, so that wherever this is cut short, the snapshot and the log hold every entry between them.
    // The new log is a header and the records kept, moved up to just after it; with none kept it starts at logFrom.
    override fun writeSnapshot(toWrite: SnapshotToWrite) = timed {
        replaceFile(directory, SNAPSHOT_FILE, encodeSnapshot(toWrite.snapshot))
        val file = checkNotNull(log) { "the storage is not loaded" }
        val dropped = (toWrite.logFrom - firstIndex).coerceIn(0L, offsets.size.toLong()).toInt()
        val keptOffsets = offsets.drop(dropped)
        val start = if (keptOffsets.isEmpty()) toWrite.logFrom else firstIndex + dropped
        val header = logHeader(start)
        val bytes = file.readAll()
        val kept = keptOffsets.firstOrNull()?.let { bytes.copyOfRange(it.toInt(), bytes.size) } ?: ByteArray(0)
        file.close()
        replaceFile(directory, LOG_FILE, header + kept)
        log = PosixFile("$directory/$LOG_FILE")
        val shift = (keptOffsets.firstOrNull() ?: 0L) - header.size
        offsets.clear()
        offsets += keptOffsets.map { it - shift }
        firstIndex = start
    }

    override fun close() {
        log?.close()
        log = null
    }

    private fun timed(write: () -> Unit) {
        val started = TimeSource.Monotonic.markNow()
        write()
        val took = started.elapsedNow()
        if (took >= slowAfter) onSlowWrite(took)
    }

    // Reads the log file, cutting off a record that was cut short at its end; one that is damaged in the middle is no
    // tear but damage, and stops the start. A file too short for its header is a new one.
    private fun loadLog(): List<LogEntry> {
        val path = "$directory/$LOG_FILE"
        val file = PosixFile(path)
        log = file
        val bytes = file.readAll()
        offsets.clear()
        val start = try {
            logStartOrNull(bytes)
        } catch (_: DamagedBytes) {
            throw StorageException("the log is of another format: $path")
        }
        if (start == null) {
            file.truncate(0)
            file.append(logHeader(1))
            file.sync()
            syncDirectory(directory)
            firstIndex = 1
            return emptyList()
        }
        firstIndex = start.firstIndex
        val entries = ArrayList<LogEntry>()
        var position = start.position
        while (position < bytes.size) {
            val (entry, next) = readRecord(bytes, position, path) ?: break
            offsets += position.toLong()
            entries += entry
            position = next
        }
        if (position < bytes.size) {
            file.truncate(position.toLong())
            file.sync()
        }
        return entries
    }

    // Returns the entry at [position] and where the next record starts, or null if the record is a tear at the end.
    private fun readRecord(bytes: ByteArray, position: Int, path: String): Pair<LogEntry, Int>? {
        if (bytes.size - position < RECORD_HEADER_BYTES) return null
        val header = ByteReader(bytes.copyOfRange(position, position + RECORD_HEADER_BYTES))
        val length = header.int()
        val checksum = header.int()
        val bodyStart = position + RECORD_HEADER_BYTES
        if (length < 0 || length > MAX_RECORD_BYTES) throw StorageException("a record of the log is damaged: $path")
        if (bodyStart.toLong() + length > bytes.size) return null
        val end = bodyStart + length
        val entry = if (Crc32.of(bytes, bodyStart, end) == checksum) decodeEntryOrNull(bytes.copyOfRange(bodyStart, end)) else null
        if (entry == null) {
            if (end == bytes.size) return null
            throw StorageException("a record of the log is damaged: $path")
        }
        return entry to end
    }

    private fun append(toWrite: EntriesToPersist) {
        val file = checkNotNull(log) { "the storage is not loaded" }
        val next = firstIndex + offsets.size
        if (toWrite.firstIndex < firstIndex || toWrite.firstIndex > next) {
            throw StorageException("entries from ${toWrite.firstIndex} do not follow the log of $firstIndex to ${next - 1}")
        }
        val keep = (toWrite.firstIndex - firstIndex).toInt()
        if (keep < offsets.size) {
            file.truncate(offsets[keep])
            while (offsets.size > keep) offsets.removeLast()
        }
        for (entry in toWrite.entries) {
            offsets += file.size
            file.append(encodeRecord(entry))
        }
        file.sync()
    }
}
