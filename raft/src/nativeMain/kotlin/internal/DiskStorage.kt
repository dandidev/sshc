package io.github.dandidev.sshc.raft.internal

import io.github.dandidev.sshc.raft.EntriesToPersist
import io.github.dandidev.sshc.raft.LogEntry
import io.github.dandidev.sshc.raft.RaftStorage
import io.github.dandidev.sshc.raft.SavedState
import io.github.dandidev.sshc.raft.StorageException
import io.github.dandidev.sshc.raft.TermAndVote
import kotlin.time.Duration
import kotlin.time.TimeSource

private const val STATE_FILE = "state"
private const val LOG_FILE = "log"
private const val MAX_RECORD_BYTES = 64 * 1024 * 1024

/**
 * The Raft log in a directory: the term and the vote in one small file that is replaced whole, the entries in a file
 * that is only appended to, a record each with its checksum. A write is on the disk when [write] returns, and one
 * that took over [slowAfter] is told to [onSlowWrite]. Reactor thread only.
 */
internal class DiskStorage(
    private val directory: String,
    private val slowAfter: Duration,
    private val onSlowWrite: (Duration) -> Unit,
) : RaftStorage {
    private var log: PosixFile? = null

    // Where each entry's record starts in the log file; entry n is at offsets[n - 1].
    private val offsets = ArrayList<Long>()

    override fun load(): SavedState? {
        makeDirectory(directory)
        val stateBytes = readFileOrNull("$directory/$STATE_FILE")
        val state = stateBytes?.let { decodeStateOrNull(it) ?: throw StorageException("the state file is damaged: $directory") }
        val entries = loadLog()
        if (state == null) {
            if (entries.isNotEmpty()) throw StorageException("there is a log but no state file: $directory")
            return null
        }
        return SavedState(state.term, state.votedFor, entries)
    }

    override fun write(termAndVote: TermAndVote?, entries: EntriesToPersist?) {
        val started = TimeSource.Monotonic.markNow()
        termAndVote?.let { replaceFile(directory, STATE_FILE, encodeState(it.term, it.votedFor)) }
        entries?.let { append(it) }
        val took = started.elapsedNow()
        if (took >= slowAfter) onSlowWrite(took)
    }

    override fun close() {
        log?.close()
        log = null
    }

    // Reads the log file, cutting off a record that was cut short at its end; one that is damaged in the middle is no
    // tear but damage, and stops the start.
    private fun loadLog(): List<LogEntry> {
        val path = "$directory/$LOG_FILE"
        val file = PosixFile(path)
        log = file
        val bytes = file.readAll()
        offsets.clear()
        if (bytes.size < LOG_HEADER_BYTES || !bytes.copyOf(LOG_HEADER_BYTES).contentEquals(logHeader())) {
            if (bytes.size >= LOG_HEADER_BYTES) throw StorageException("the log is of another format: $path")
            file.truncate(0)
            file.append(logHeader())
            file.sync()
            syncDirectory(directory)
            return emptyList()
        }
        val entries = ArrayList<LogEntry>()
        var position = LOG_HEADER_BYTES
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
        if (toWrite.firstIndex < 1 || toWrite.firstIndex > offsets.size + 1L) {
            throw StorageException("entries from ${toWrite.firstIndex} do not follow the log of ${offsets.size}")
        }
        val keep = (toWrite.firstIndex - 1).toInt()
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
