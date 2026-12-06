@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.raft.internal

import io.github.dandidev.sshc.raft.EntryKind
import io.github.dandidev.sshc.raft.LogEntry
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import libraft.RAFT_BARRIER
import libraft.RAFT_CHANGE
import libraft.RAFT_COMMAND
import libraft.raft_entry
import libraft.raft_malloc
import platform.posix.memcpy

// Entries as libraft holds them: one array, whose buffers all point into one batch of memory that was made by raft_malloc.

/**
 * Returns [entries] as a native array of raft_entry over one batch, both made by raft_malloc, or null if there are
 * none. Whoever is given them frees them as libraft's rules say; the array of those that are only lent is freed by
 * the caller.
 */
internal fun nativeEntriesOf(entries: List<LogEntry>): CPointer<raft_entry>? {
    if (entries.isEmpty()) return null
    val batch = checkNotNull(raft_malloc(entries.sumOf { it.bytes.size }.coerceAtLeast(1).convert())).reinterpret<ByteVar>()
    val array = checkNotNull(raft_malloc((entries.size * sizeOf<raft_entry>()).convert())).reinterpret<raft_entry>()
    var offset = 0L
    entries.forEachIndexed { i, entry ->
        val base = checkNotNull(interpretCPointer<ByteVar>(batch.rawValue + offset))
        if (entry.bytes.isNotEmpty()) entry.bytes.usePinned { memcpy(base, it.addressOf(0), entry.bytes.size.convert()) }
        val slot = array[i]
        slot.term = entry.term.toULong()
        slot.type = rawTypeOf(entry.kind)
        slot.buf.base = base
        slot.buf.len = entry.bytes.size.convert()
        slot.batch = batch
        offset += entry.bytes.size
    }
    return array
}

/** Returns the entry [index] of the native [array] as a [LogEntry], whose bytes are a copy. */
internal fun logEntryAt(array: CPointer<raft_entry>, index: Int): LogEntry {
    val slot = array[index]
    val bytes = slot.buf.base?.reinterpret<ByteVar>()?.readBytes(slot.buf.len.toInt()) ?: ByteArray(0)
    return LogEntry(slot.term.toLong(), kindOf(slot.type), bytes)
}

private fun rawTypeOf(kind: EntryKind) = when (kind) {
    EntryKind.COMMAND -> RAFT_COMMAND
    EntryKind.CONFIGURATION -> RAFT_CHANGE
    EntryKind.BARRIER -> RAFT_BARRIER
}

private fun kindOf(type: UInt): EntryKind = when (type) {
    RAFT_COMMAND -> EntryKind.COMMAND
    RAFT_CHANGE -> EntryKind.CONFIGURATION
    RAFT_BARRIER -> EntryKind.BARRIER
    else -> error("unknown entry type $type")
}

/** Returns the kind a stored raft entry type means; used for what a message carries. */
internal fun kindOfRawType(type: UInt): EntryKind? = when (type) {
    RAFT_COMMAND -> EntryKind.COMMAND
    RAFT_CHANGE -> EntryKind.CONFIGURATION
    RAFT_BARRIER -> EntryKind.BARRIER
    else -> null
}
