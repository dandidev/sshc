package io.github.dandidev.sshc.raft.internal

import io.github.dandidev.sshc.codec.ByteReader
import io.github.dandidev.sshc.codec.ByteWriter
import io.github.dandidev.sshc.codec.DamagedBytes
import io.github.dandidev.sshc.raft.LogEntry
import io.github.dandidev.sshc.raft.NodeId
import io.github.dandidev.sshc.raft.Snapshot

// The bytes of the three files on disk, each starting with its own magic and the version of its format.

private const val STATE_FORMAT_VERSION = 1
private const val STATE_MAGIC = 0x53525354 // "SRST"
private const val LOG_MAGIC = 0x53524C47 // "SRLG"
private const val SNAPSHOT_FORMAT_VERSION = 1
private const val SNAPSHOT_MAGIC = 0x53524E53 // "SRNS"

// Version 1 of the log starts at index 1; version 2 says where it starts, as a snapshot drops what is before.
private const val LOG_FROM_ONE_VERSION = 1
private const val LOG_VERSION = 2

/** The term and the vote as the state file holds them. */
internal class StoredVote(val term: Long, val votedFor: NodeId?)

// A file that is replaced whole: its magic, its version, what it holds, and the checksum of all that at the end.
private fun checkedFile(magic: Int, version: Int, fill: ByteWriter.() -> Unit): ByteArray {
    val body = ByteWriter().apply {
        int(magic)
        int(version)
        fill()
    }.toByteArray()
    return body + ByteWriter().apply { int(Crc32.of(body)) }.toByteArray()
}

// Returns what [read] makes of the body of a file that [checkedFile] wrote, or null if its checksum, magic or version
// is not the one, it is damaged, or [read] doesn't use all of it.
private fun <T> readCheckedFileOrNull(bytes: ByteArray, magic: Int, version: Int, read: ByteReader.() -> T?): T? = try {
    if (bytes.size < Int.SIZE_BYTES) {
        null
    } else {
        val bodySize = bytes.size - Int.SIZE_BYTES
        val reader = ByteReader(bytes.copyOf(bodySize))
        when {
            ByteReader(bytes.copyOfRange(bodySize, bytes.size)).int() != Crc32.of(bytes, 0, bodySize) -> null
            reader.int() != magic || reader.int() != version -> null
            else -> reader.read().takeIf { reader.left == 0 }
        }
    }
} catch (_: DamagedBytes) {
    null
}

/** Returns the bytes of the state file for [term] and [votedFor]. */
internal fun encodeState(term: Long, votedFor: NodeId?): ByteArray = checkedFile(STATE_MAGIC, STATE_FORMAT_VERSION) {
    long(term)
    long(votedFor?.number ?: 0L)
}

/** Returns what the state file [bytes] hold, or null if they are damaged or of another version. */
internal fun decodeStateOrNull(bytes: ByteArray): StoredVote? = readCheckedFileOrNull(bytes, STATE_MAGIC, STATE_FORMAT_VERSION) {
    val term = long()
    val voted = long()
    if (term < 0) null else StoredVote(term, voted.takeIf { it != 0L }?.let(::NodeId))
}

/** Returns the header that starts a log file whose first entry is [firstIndex]. */
internal fun logHeader(firstIndex: Long): ByteArray = ByteWriter().apply {
    int(LOG_MAGIC)
    int(LOG_VERSION)
    long(firstIndex)
}.toByteArray()

/** Where the entries of a log file begin, and the index of the first. */
internal class LogStart(val position: Int, val firstIndex: Long)

/**
 * Returns where the entries of the log file [bytes] begin, or null if the file is too short to say; a header of
 * another kind or version, or a first index below 1, is [DamagedBytes].
 */
internal fun logStartOrNull(bytes: ByteArray): LogStart? {
    val reader = ByteReader(bytes)
    if (reader.left < 2 * Int.SIZE_BYTES) return null
    if (reader.int() != LOG_MAGIC) throw DamagedBytes()
    return when (reader.int()) {
        LOG_FROM_ONE_VERSION -> LogStart(2 * Int.SIZE_BYTES, firstIndex = 1)
        LOG_VERSION -> {
            if (reader.left < Long.SIZE_BYTES) return null
            val firstIndex = reader.long()
            if (firstIndex < 1) throw DamagedBytes()
            LogStart(2 * Int.SIZE_BYTES + Long.SIZE_BYTES, firstIndex)
        }
        else -> throw DamagedBytes()
    }
}

/** Returns the bytes of the snapshot file for [snapshot], with its checksum at the end. */
internal fun encodeSnapshot(snapshot: Snapshot): ByteArray = checkedFile(SNAPSHOT_MAGIC, SNAPSHOT_FORMAT_VERSION) {
    long(snapshot.index)
    long(snapshot.term)
    long(snapshot.configurationIndex)
    bytes(snapshot.configuration)
    bytes(snapshot.state)
}

/** Returns the snapshot that the snapshot file [bytes] hold, or null if they are damaged or of another version. */
internal fun decodeSnapshotOrNull(bytes: ByteArray): Snapshot? = readCheckedFileOrNull(bytes, SNAPSHOT_MAGIC, SNAPSHOT_FORMAT_VERSION) {
    val index = long()
    val term = long()
    val configurationIndex = long()
    val configuration = bytes()
    val state = bytes()
    val isRight = index >= 1 && term >= 1 && configurationIndex in 1..index
    if (isRight) Snapshot(index, term, configurationIndex, configuration, state) else null
}

/** Returns [entry] as a record: the length of its body, the body's checksum, then the body. */
internal fun encodeRecord(entry: LogEntry): ByteArray {
    val body = ByteWriter().apply { entry(entry) }.toByteArray()
    return ByteWriter().apply {
        int(body.size)
        int(Crc32.of(body))
    }.toByteArray() + body
}

/** Returns the entry that the record [body] holds, or null if it is damaged. */
internal fun decodeEntryOrNull(body: ByteArray): LogEntry? = try {
    val reader = ByteReader(body)
    val entry = reader.entry()
    if (reader.left != 0) null else entry
} catch (_: DamagedBytes) {
    null
}

internal const val RECORD_HEADER_BYTES = 2 * Int.SIZE_BYTES
