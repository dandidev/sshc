@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.raft.internal

import io.github.dandidev.sshc.raft.EntriesToPersist
import io.github.dandidev.sshc.raft.EntryKind
import io.github.dandidev.sshc.raft.LogEntry
import io.github.dandidev.sshc.raft.NodeId
import io.github.dandidev.sshc.raft.Outgoing
import io.github.dandidev.sshc.raft.RaftEvent
import io.github.dandidev.sshc.raft.RaftNode
import io.github.dandidev.sshc.raft.RaftUpdate
import io.github.dandidev.sshc.raft.SavedState
import io.github.dandidev.sshc.raft.TermAndVote
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.get
import kotlinx.cinterop.value
import libraft.RAFT_PERSISTED_ENTRIES
import libraft.RAFT_RECEIVE
import libraft.RAFT_START
import libraft.RAFT_SUBMIT
import libraft.RAFT_TIMEOUT
import libraft.RAFT_UPDATE_COMMIT_INDEX
import libraft.RAFT_UPDATE_CURRENT_TERM
import libraft.RAFT_UPDATE_ENTRIES
import libraft.RAFT_UPDATE_MESSAGES
import libraft.RAFT_UPDATE_TIMEOUT
import libraft.RAFT_UPDATE_VOTED_FOR
import libraft.RAFT_VOTER
import libraft.raft
import libraft.raft_buffer
import libraft.raft_close
import libraft.raft_commit_index
import libraft.raft_configuration
import libraft.raft_configuration_add
import libraft.raft_configuration_close
import libraft.raft_configuration_encode
import libraft.raft_configuration_init
import libraft.raft_current_term
import libraft.raft_event
import libraft.raft_free
import libraft.raft_init
import libraft.raft_set_heartbeat_timeout
import libraft.raft_leader
import libraft.raft_seed
import libraft.raft_step
import libraft.raft_timeout
import libraft.raft_update
import libraft.raft_voted_for
import platform.posix.memset
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val FIRST_TERM = 1L
private const val LEADER_STATE = 3 // RAFT_LEADER in raft.h

// What libraft is told is free on the disk; it refuses a command when this is below its own limit, which is 0.
private const val DISK_CAPACITY = 1000

// How often a leader tells its followers that it is there, and so what is committed: a follower applies a command
// only then, so this is what a person on a follower waits for most (libraft's own is 100 ms; measured in load-run.md).
private val HEARTBEAT = 50.milliseconds

/**
 * The adapter over libraft's `raft_step`: it turns [RaftEvent]s into the events of libraft and what libraft says into a
 * [RaftUpdate], and keeps native memory to itself, following the rules that libraft's own tests show. It holds a copy
 * of the whole log, as libraft names the entries of a message only by their place in it. Reactor thread only.
 */
internal class LibRaftNode(
    private val id: NodeId,
    private val voters: List<NodeId>,
    seed: Int,
) : RaftNode {
    private val server = nativeHeap.alloc<raft>()
    private val addresses = mutableMapOf<NodeId, CPointer<ByteVar>>()

    // Index 1 is the first entry.
    private val log = ArrayList<LogEntry>()
    private var applied = 0L

    init {
        memset(server.ptr, 0, sizeOf<raft>().convert())
        check(raft_init(server.ptr, null, null, id.number.toULong(), id.number.toString()) == 0)
        raft_set_heartbeat_timeout(server.ptr, HEARTBEAT.inWholeMilliseconds.toUInt())
        raft_seed(server.ptr, seed.toUInt())
    }

    override val isLeader: Boolean get() = server.state.toInt() == LEADER_STATE

    override val leader: NodeId?
        get() = memScoped {
            val leaderId = alloc<kotlinx.cinterop.ULongVar>()
            val address = alloc<kotlinx.cinterop.CPointerVar<ByteVar>>()
            raft_leader(server.ptr, leaderId.ptr, address.ptr)
            leaderId.value.takeIf { it != 0uL }?.let { NodeId(it.toLong()) }
        }

    override fun step(event: RaftEvent): RaftUpdate = when (event) {
        is RaftEvent.Start -> start(event)
        is RaftEvent.Received -> receive(event)
        is RaftEvent.TimePassed -> drive(event.now) { it.type = RAFT_TIMEOUT }
        is RaftEvent.Submit -> submit(event)
        is RaftEvent.Persisted -> drive(event.now) {
            it.type = RAFT_PERSISTED_ENTRIES
            it.persisted_entries.index = event.lastIndex.toULong()
        }
    }

    override fun close() {
        raft_close(server.ptr, null)
        addresses.values.forEach { nativeHeap.free(it.rawValue) }
        nativeHeap.free(server.rawPtr)
    }

    private fun start(event: RaftEvent.Start): RaftUpdate {
        val saved = event.saved
        val state = saved ?: SavedState(FIRST_TERM, null, listOf(LogEntry(FIRST_TERM, EntryKind.CONFIGURATION, configurationBytes())))
        log.clear()
        log += state.entries
        val entries = nativeEntriesOf(state.entries)
        val update = drive(event.now) {
            it.type = RAFT_START
            it.start.term = state.term.toULong()
            it.start.voted_for = (state.votedFor?.number ?: 0L).toULong()
            it.start.start_index = 1uL
            it.start.entries = entries
            it.start.n_entries = state.entries.size.toUInt()
        }
        // The caller keeps the entries that libraft was given as read, and so it is told to write a new cluster's own.
        if (entries != null) {
            raft_free(entries.pointed.batch)
            raft_free(entries)
        }
        return if (saved != null) update else RaftUpdate(
            termAndVote = TermAndVote(state.term, state.votedFor),
            entries = EntriesToPersist(1, state.entries),
            messages = update.messages,
            committed = update.committed,
            nextTimeoutAt = update.nextTimeoutAt,
            wasSubmitRefused = false,
        )
    }

    private fun receive(event: RaftEvent.Received): RaftUpdate {
        val decoded = MessageCodec.decodeOrNull(event.from, event.bytes, addressFor(event.from)) ?: return NOTHING_TO_DO
        try {
            return drive(event.now) {
                it.type = RAFT_RECEIVE
                it.receive.message = decoded.message
            }
        } finally {
            decoded.free()
        }
    }

    private fun submit(event: RaftEvent.Submit): RaftUpdate {
        val term = raft_current_term(server.ptr).toLong()
        val entries = checkNotNull(nativeEntriesOf(listOf(LogEntry(term, EntryKind.COMMAND, event.command))))
        var isRefused = false
        val update = drive(event.now, onRefused = { isRefused = true }) {
            it.type = RAFT_SUBMIT
            it.submit.entries = entries
            it.submit.n = 1u
        }
        // A command that was taken is in the update's entries, which free their batch; one that wasn't is still ours.
        if (isRefused) raft_free(entries.pointed.batch)
        raft_free(entries)
        return if (isRefused) RaftUpdate(null, null, emptyList(), emptyList(), null, wasSubmitRefused = true) else update
    }

    // Gives libraft one event and reads what it says, in the order the caller is to do it; onRefused is told if
    // libraft turns the event down, which only a command can be, and any other refusal stops the node.
    private fun drive(now: Duration, onRefused: () -> Unit = { error("libraft refused an event") }, fill: (raft_event) -> Unit): RaftUpdate =
        memScoped {
            val event = alloc<raft_event>()
            val update = alloc<raft_update>()
            memset(event.ptr, 0, sizeOf<raft_event>().convert())
            memset(update.ptr, 0, sizeOf<raft_update>().convert())
            event.time = now.inWholeMilliseconds.toULong()
            event.capacity = DISK_CAPACITY.toUShort()
            fill(event)
            if (raft_step(server.ptr, event.ptr, update.ptr) != 0) {
                onRefused()
                return@memScoped NOTHING_TO_DO
            }
            readUpdate(update)
        }

    private fun readUpdate(update: raft_update): RaftUpdate {
        val flags = update.flags
        fun has(flag: Int) = flags and flag.convert() != 0u
        val termAndVote = if (has(RAFT_UPDATE_CURRENT_TERM) || has(RAFT_UPDATE_VOTED_FOR)) {
            val voted = raft_voted_for(server.ptr).toLong()
            TermAndVote(raft_current_term(server.ptr).toLong(), voted.takeIf { it != 0L }?.let(::NodeId))
        } else null
        val entries = if (has(RAFT_UPDATE_ENTRIES)) takeEntries(update) else null
        val messages = if (has(RAFT_UPDATE_MESSAGES)) {
            (0 until update.messages.n.toInt()).mapNotNull { i ->
                val message = checkNotNull(update.messages.batch)[i]
                MessageCodec.encode(message) { index -> log[(index - 1).toInt()] }?.let { Outgoing(NodeId(message.server_id.toLong()), it) }
            }
        } else emptyList()
        val committed = if (has(RAFT_UPDATE_COMMIT_INDEX)) takeCommitted() else emptyList()
        val nextTimeoutAt = if (has(RAFT_UPDATE_TIMEOUT)) raft_timeout(server.ptr).toLong().milliseconds else null
        return RaftUpdate(termAndVote, entries, messages, committed, nextTimeoutAt, wasSubmitRefused = false)
    }

    // Copies the entries to write and makes them the end of the log's copy; libraft hands the batch over.
    private fun takeEntries(update: raft_update): EntriesToPersist {
        val first = update.entries.index.toLong()
        val batch = checkNotNull(update.entries.batch)
        val taken = List(update.entries.n.toInt()) { logEntryAt(batch, it) }
        raft_free(batch.pointed.batch)
        while (log.size >= first) log.removeLast()
        log += taken
        return EntriesToPersist(first, taken)
    }

    private fun takeCommitted(): List<ByteArray> {
        val commit = raft_commit_index(server.ptr).toLong()
        val commands = (applied + 1..commit).map { log[(it - 1).toInt()] }.filter { it.kind == EntryKind.COMMAND }.map { it.bytes }
        applied = commit
        return commands
    }

    // The first entry of a new cluster: its members, all voters, each by the number that is also its address.
    private fun configurationBytes(): ByteArray = memScoped {
        val configuration = alloc<raft_configuration>()
        raft_configuration_init(configuration.ptr)
        for (voter in voters) {
            check(raft_configuration_add(configuration.ptr, voter.number.toULong(), voter.number.toString(), RAFT_VOTER.convert()) == 0)
        }
        val buffer = alloc<raft_buffer>()
        check(raft_configuration_encode(configuration.ptr, buffer.ptr) == 0)
        val bytes = checkNotNull(buffer.base).reinterpret<ByteVar>().readBytes(buffer.len.toInt())
        raft_free(buffer.base)
        raft_configuration_close(configuration.ptr)
        bytes
    }

    // The address of a node as libraft keeps it: the number as text, which lives as long as this node does.
    private fun addressFor(node: NodeId): CPointer<ByteVar> = addresses.getOrPut(node) {
        val text = node.number.toString()
        val memory = nativeHeap.allocArray<ByteVar>(text.length + 1)
        text.encodeToByteArray().forEachIndexed { i, byte -> memory[i] = byte }
        memory[text.length] = 0
        memory
    }

    private companion object {
        val NOTHING_TO_DO = RaftUpdate(null, null, emptyList(), emptyList(), null, wasSubmitRefused = false)
    }
}
