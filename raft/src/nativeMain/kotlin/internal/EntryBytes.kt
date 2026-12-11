package io.github.dandidev.sshc.raft.internal

import io.github.dandidev.sshc.codec.ByteReader
import io.github.dandidev.sshc.codec.ByteWriter
import io.github.dandidev.sshc.codec.DamagedBytes
import io.github.dandidev.sshc.raft.EntryKind
import io.github.dandidev.sshc.raft.LogEntry

// One entry as bytes, the same in the log file and in a message: its term, the code of its kind, then its bytes.

// The codes are on disk, so they never change; a new kind gets a new code.
private val KIND_CODES = mapOf(EntryKind.COMMAND to 0, EntryKind.CONFIGURATION to 1, EntryKind.BARRIER to 2)

/** Writes [entry]. */
internal fun ByteWriter.entry(entry: LogEntry) {
    long(entry.term)
    byte(KIND_CODES.getValue(entry.kind))
    bytes(entry.bytes)
}

/** Reads an entry that [ByteWriter.entry] wrote, and raises [DamagedBytes] for a term below 0 or a kind with no code. */
internal fun ByteReader.entry(): LogEntry {
    val term = long()
    val code = byte()
    val kind = KIND_CODES.entries.firstOrNull { it.value == code }?.key ?: throw DamagedBytes()
    if (term < 0) throw DamagedBytes()
    return LogEntry(term, kind, bytes())
}
