@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.raft.internal

import io.github.dandidev.sshc.raft.LogEntry
import io.github.dandidev.sshc.raft.NodeId
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import libraft.RAFT_APPEND_ENTRIES
import libraft.RAFT_APPEND_ENTRIES_RESULT
import libraft.RAFT_INSTALL_SNAPSHOT
import libraft.RAFT_REQUEST_VOTE
import libraft.RAFT_REQUEST_VOTE_RESULT
import libraft.RAFT_TIMEOUT_NOW
import libraft.raft_free
import libraft.raft_malloc
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.memcpy
import io.github.dandidev.sshc.raft.Snapshot
import libraft.raft_message
import platform.posix.memset

// A message between two nodes as bytes: the type, then the fields of what libraft made of it.

private const val MAX_ENTRY_BYTES_PER_MESSAGE = 64 * 1024 * 1024

/** A message that came in, in native memory, which libraft reads during one step; [free] gives back what is ours. */
internal class DecodedMessage(val message: CPointer<raft_message>) {
    /** Frees the message, and the array of entries of an append, whose batch libraft frees itself. */
    fun free() {
        val value = message.pointed
        if (value.type == RAFT_APPEND_ENTRIES && value.append_entries.n_entries > 0u) raft_free(value.append_entries.entries)
        nativeHeap.free(message.rawValue)
    }
}

/** Turns the messages of libraft into bytes and back. */
internal object MessageCodec {
    /**
     * Returns [message] as bytes, the entries of an append taken from the log with [entryAt] by their index and what an
     * InstallSnapshot sends from [snapshot], or null for a kind that is not carried or a snapshot that is not the one
     * the message names.
     */
    fun encode(message: raft_message, entryAt: (Long) -> LogEntry, snapshot: Snapshot?): ByteArray? {
        val out = ByteWriter()
        when (message.type) {
            RAFT_APPEND_ENTRIES -> {
                val m = message.append_entries
                out.byte(KIND_APPEND_ENTRIES)
                out.byte(m.version.toInt())
                out.long(m.term.toLong())
                out.long(m.prev_log_index.toLong())
                out.long(m.prev_log_term.toLong())
                out.long(m.leader_commit.toLong())
                out.int(m.n_entries.toInt())
                for (i in 1..m.n_entries.toLong()) out.entry(entryAt(m.prev_log_index.toLong() + i))
            }
            RAFT_APPEND_ENTRIES_RESULT -> {
                val m = message.append_entries_result
                out.byte(KIND_APPEND_ENTRIES_RESULT)
                out.byte(m.version.toInt())
                out.long(m.term.toLong())
                out.long(m.rejected.toLong())
                out.long(m.last_log_index.toLong())
                out.short(m.features.toInt())
                out.short(m.capacity.toInt())
            }
            RAFT_REQUEST_VOTE -> {
                val m = message.request_vote
                out.byte(KIND_REQUEST_VOTE)
                out.byte(m.version.toInt())
                out.long(m.term.toLong())
                out.long(m.candidate_id.toLong())
                out.long(m.last_log_index.toLong())
                out.long(m.last_log_term.toLong())
                out.boolean(m.disrupt_leader)
                out.boolean(m.pre_vote)
            }
            RAFT_REQUEST_VOTE_RESULT -> {
                val m = message.request_vote_result
                out.byte(KIND_REQUEST_VOTE_RESULT)
                out.byte(m.version.toInt())
                out.long(m.term.toLong())
                out.boolean(m.vote_granted)
                out.boolean(m.pre_vote)
                out.short(m.features.toInt())
                out.short(m.capacity.toInt())
            }
            RAFT_INSTALL_SNAPSHOT -> {
                // libraft names the snapshot only, and the caller fills in what it holds.
                val m = message.install_snapshot
                if (snapshot == null || snapshot.index != m.last_index.toLong()) return null
                out.byte(KIND_INSTALL_SNAPSHOT)
                out.byte(m.version.toInt())
                out.long(m.term.toLong())
                out.long(m.last_index.toLong())
                out.long(m.last_term.toLong())
                out.long(snapshot.configurationIndex)
                out.bytes(snapshot.configuration)
                out.bytes(snapshot.state)
            }
            RAFT_TIMEOUT_NOW -> {
                val m = message.timeout_now
                out.byte(KIND_TIMEOUT_NOW)
                out.byte(m.version.toInt())
                out.long(m.term.toLong())
                out.long(m.last_log_index.toLong())
                out.long(m.last_log_term.toLong())
            }
            else -> return null
        }
        return out.toByteArray()
    }

    /**
     * Returns [bytes] from the node [from] as a message in native memory, whose address for libraft is [address], or
     * null if they are damaged or of a kind that is not carried.
     */
    fun decodeOrNull(from: NodeId, bytes: ByteArray, address: CPointer<ByteVar>): DecodedMessage? {
        val message = nativeHeap.alloc<raft_message>()
        memset(message.ptr, 0, sizeOf<raft_message>().convert())
        message.server_id = from.number.toULong()
        message.server_address = address
        val decoded = DecodedMessage(message.ptr)
        return try {
            fill(message, ByteReader(bytes))
            decoded
        } catch (_: DamagedBytes) {
            decoded.free()
            null
        }
    }

    private fun fill(message: raft_message, reader: ByteReader) {
        when (reader.byte()) {
            KIND_APPEND_ENTRIES -> {
                message.type = RAFT_APPEND_ENTRIES
                val m = message.append_entries
                m.version = reader.byte().toUByte()
                m.term = reader.long().toULong()
                m.prev_log_index = reader.long().toULong()
                m.prev_log_term = reader.long().toULong()
                m.leader_commit = reader.long().toULong()
                val count = reader.int()
                if (count < 0 || count > reader.left / MIN_ENTRY_BYTES) throw DamagedBytes()
                val entries = List(count) { reader.entry() }
                if (entries.sumOf { it.bytes.size.toLong() } > MAX_ENTRY_BYTES_PER_MESSAGE) throw DamagedBytes()
                m.entries = nativeEntriesOf(entries)
                m.n_entries = count.toUInt()
            }
            KIND_APPEND_ENTRIES_RESULT -> {
                message.type = RAFT_APPEND_ENTRIES_RESULT
                val m = message.append_entries_result
                m.version = reader.byte().toUByte()
                m.term = reader.long().toULong()
                m.rejected = reader.long().toULong()
                m.last_log_index = reader.long().toULong()
                m.features = reader.short().toUShort()
                m.capacity = reader.short().toUShort()
            }
            KIND_REQUEST_VOTE -> {
                message.type = RAFT_REQUEST_VOTE
                val m = message.request_vote
                m.version = reader.byte().toUByte()
                m.term = reader.long().toULong()
                m.candidate_id = reader.long().toULong()
                m.last_log_index = reader.long().toULong()
                m.last_log_term = reader.long().toULong()
                m.disrupt_leader = reader.boolean()
                m.pre_vote = reader.boolean()
            }
            KIND_REQUEST_VOTE_RESULT -> {
                message.type = RAFT_REQUEST_VOTE_RESULT
                val m = message.request_vote_result
                m.version = reader.byte().toUByte()
                m.term = reader.long().toULong()
                m.vote_granted = reader.boolean()
                m.pre_vote = reader.boolean()
                m.features = reader.short().toUShort()
                m.capacity = reader.short().toUShort()
            }
            KIND_INSTALL_SNAPSHOT -> {
                val m = message.install_snapshot
                m.version = reader.byte().toUByte()
                m.term = reader.long().toULong()
                m.last_index = reader.long().toULong()
                m.last_term = reader.long().toULong()
                m.conf_index = reader.long().toULong()
                val configuration = reader.bytes()
                val state = reader.bytes()
                if (reader.left != 0 || m.last_index == 0uL || m.last_term == 0uL) throw DamagedBytes()
                // libraft frees both, on every way through, once the message is taken.
                decodeConfigurationInto(configuration, m.conf)
                m.data.base = checkNotNull(raft_malloc(state.size.coerceAtLeast(1).convert()))
                if (state.isNotEmpty()) state.usePinned { memcpy(m.data.base, it.addressOf(0), state.size.convert()) }
                m.data.len = state.size.convert()
                message.type = RAFT_INSTALL_SNAPSHOT
            }
            KIND_TIMEOUT_NOW -> {
                message.type = RAFT_TIMEOUT_NOW
                val m = message.timeout_now
                m.version = reader.byte().toUByte()
                m.term = reader.long().toULong()
                m.last_log_index = reader.long().toULong()
                m.last_log_term = reader.long().toULong()
            }
            else -> throw DamagedBytes()
        }
        if (reader.left != 0) throw DamagedBytes()
    }

    private const val KIND_APPEND_ENTRIES = 1
    private const val KIND_APPEND_ENTRIES_RESULT = 2
    private const val KIND_REQUEST_VOTE = 3
    private const val KIND_REQUEST_VOTE_RESULT = 4
    private const val KIND_TIMEOUT_NOW = 5
    private const val KIND_INSTALL_SNAPSHOT = 6

    // An entry is at least a term, a kind and a length.
    private const val MIN_ENTRY_BYTES = Long.SIZE_BYTES + 1 + Int.SIZE_BYTES
}
