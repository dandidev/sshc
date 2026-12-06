package io.github.dandidev.sshc.raft.internal

import io.github.dandidev.sshc.raft.EntryKind
import io.github.dandidev.sshc.raft.LogEntry
import io.github.dandidev.sshc.raft.NodeId

// The bytes of the two files on disk, each starting with its own magic and the version of the format.

internal const val FORMAT_VERSION = 1
private const val STATE_MAGIC = 0x53525354 // "SRST"
internal const val LOG_MAGIC = 0x53524C47 // "SRLG"

/** The term and the vote as the state file holds them. */
internal class StoredVote(val term: Long, val votedFor: NodeId?)

/** Returns the bytes of the state file for [term] and [votedFor]. */
internal fun encodeState(term: Long, votedFor: NodeId?): ByteArray {
    val body = ByteWriter().apply {
        int(STATE_MAGIC)
        int(FORMAT_VERSION)
        long(term)
        long(votedFor?.number ?: 0L)
    }.toByteArray()
    return body + ByteWriter().apply { int(Crc32.of(body)) }.toByteArray()
}

/** Returns what the state file [bytes] hold, or null if they are damaged or of another version. */
internal fun decodeStateOrNull(bytes: ByteArray): StoredVote? = try {
    if (bytes.size < Int.SIZE_BYTES) {
        null
    } else {
        val bodySize = bytes.size - Int.SIZE_BYTES
        val reader = ByteReader(bytes)
        if (ByteReader(bytes.copyOfRange(bodySize, bytes.size)).int() != Crc32.of(bytes, 0, bodySize)) {
            null
        } else if (reader.int() != STATE_MAGIC || reader.int() != FORMAT_VERSION) {
            null
        } else {
            val term = reader.long()
            val voted = reader.long()
            if (reader.left != Int.SIZE_BYTES || term < 0) null else StoredVote(term, voted.takeIf { it != 0L }?.let(::NodeId))
        }
    }
} catch (_: DamagedBytes) {
    null
}

/** Returns the header that starts a log file. */
internal fun logHeader(): ByteArray = ByteWriter().apply {
    int(LOG_MAGIC)
    int(FORMAT_VERSION)
}.toByteArray()

internal val LOG_HEADER_BYTES = logHeader().size

/** Returns [entry] as a record: the length of its body, the body's checksum, then the body. */
internal fun encodeRecord(entry: LogEntry): ByteArray {
    val body = ByteWriter().apply {
        long(entry.term)
        byte(entry.kind.ordinal)
        bytes(entry.bytes)
    }.toByteArray()
    return ByteWriter().apply {
        int(body.size)
        int(Crc32.of(body))
    }.toByteArray() + body
}

/** Returns the entry that the record [body] holds, or null if it is damaged. */
internal fun decodeEntryOrNull(body: ByteArray): LogEntry? = try {
    val reader = ByteReader(body)
    val term = reader.long()
    val kind = EntryKind.entries.getOrNull(reader.byte())
    val bytes = reader.bytes()
    if (kind == null || term < 0 || reader.left != 0) null else LogEntry(term, kind, bytes)
} catch (_: DamagedBytes) {
    null
}

internal const val RECORD_HEADER_BYTES = 2 * Int.SIZE_BYTES
