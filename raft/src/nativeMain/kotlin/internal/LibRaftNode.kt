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
import io.github.dandidev.sshc.raft.Snapshot
import io.github.dandidev.sshc.raft.SnapshotToWrite
import io.github.dandidev.sshc.raft.StorageException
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
import libraft.RAFT_PERSISTED_SNAPSHOT
import libraft.RAFT_SNAPSHOT
import libraft.RAFT_UPDATE_SNAPSHOT
import libraft.raft_snapshot_metadata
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
import libraft.raft_state
import libraft.raft_step
import libraft.raft_timeout
import libraft.raft_update
import libraft.raft_voted_for
import platform.posix.memset
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val FIRST_TERM = 1L

// What libraft is told is free on the disk; it refuses a command when this is below its own limit, which is 0.
private const val DISK_CAPACITY = 1000

/**
 * The adapter over libraft's `raft_step`: it turns [RaftEvent]s into the events of libraft and what libraft says into a
 * [RaftUpdate], and keeps native memory to itself, following the rules that libraft's own tests show. It holds a copy
 * of the log since the last snapshot but [snapshotKeep] entries, as libraft names the entries of a message only by
 * their place in it, and the last snapshot, as libraft sends one only by its index. A leader is due every [heartbeat];
 * a snapshot every [snapshotEvery] entries applied. Reactor thread only.
 */
internal class LibRaftNode(
    private val id: NodeId,
    private val voters: List<NodeId>,
    seed: Int,
    private val heartbeat: Duration,
    private val snapshotEvery: Long,
    private val snapshotKeep: Long,
) : RaftNode {
    private val server = nativeHeap.alloc<raft>()
    private val addresses = mutableMapOf<NodeId, CPointer<ByteVar>>()

    // The copy of the log, whose first entry is the one at index logStart.
    private val log = ArrayList<LogEntry>()
    private var logStart = 1L
    private var applied = 0L

    // The last snapshot, and the last configuration applied, by its index, which the next snapshot holds.
    private var snapshot: Snapshot? = null
    private var configurationIndex = 0L
    private var configuration = ByteArray(0)

    // The snapshot the leader sent, between its writing and the event that says it is written.
    private var installing: Snapshot? = null

    init {
        memset(server.ptr, 0, sizeOf<raft>().convert())
        check(raft_init(server.ptr, null, null, id.number.toULong(), id.number.toString()) == 0)
        raft_set_heartbeat_timeout(server.ptr, heartbeat.inWholeMilliseconds.toUInt())
        raft_seed(server.ptr, seed.toUInt())
    }

    override val isLeader: Boolean get() = server.state.toUInt() == raft_state.RAFT_LEADER.value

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
        is RaftEvent.TimePassed -> passTime(event.now)
        is RaftEvent.Submit -> submit(event)
        is RaftEvent.Persisted -> drive(event.now) {
            it.type = RAFT_PERSISTED_ENTRIES
            it.persisted_entries.index = event.lastIndex.toULong()
        }
        is RaftEvent.SnapshotTaken -> takeSnapshot(event)
        is RaftEvent.SnapshotPersisted -> finishInstalling(event)
    }

    override fun close() {
        raft_close(server.ptr, null)
        addresses.values.forEach { nativeHeap.free(it.rawValue) }
        nativeHeap.free(server.rawPtr)
    }

    // With a snapshot, libraft takes it as committed and applied, and the caller has its state from the snapshot.
    private fun start(event: RaftEvent.Start): RaftUpdate = memScoped {
        val saved = event.saved
        val state = saved ?: SavedState(FIRST_TERM, null, listOf(LogEntry(FIRST_TERM, EntryKind.CONFIGURATION, configurationBytes())))
        log.clear()
        log += state.entries
        logStart = state.firstIndex
        state.snapshot?.let(::takeAsApplied)
        val metadata = state.snapshot?.let { saved ->
            alloc<raft_snapshot_metadata>().also {
                try {
                    fillMetadata(it, saved)
                } catch (_: DamagedBytes) {
                    throw StorageException("the configuration in the snapshot is damaged")
                }
            }
        }
        val entries = nativeEntriesOf(state.entries)
        val update = drive(event.now) {
            it.type = RAFT_START
            it.start.term = state.term.toULong()
            it.start.voted_for = (state.votedFor?.number ?: 0L).toULong()
            it.start.metadata = metadata?.ptr
            it.start.start_index = state.firstIndex.toULong()
            it.start.entries = entries
            it.start.n_entries = state.entries.size.toUInt()
        }
        // The caller keeps the entries that libraft was given as read, and so it is told to write a new cluster's own.
        if (entries != null) {
            raft_free(entries.pointed.batch)
            raft_free(entries)
        }
        if (saved != null) update else RaftUpdate(
            termAndVote = TermAndVote(state.term, state.votedFor),
            entries = EntriesToPersist(1, state.entries),
            messages = update.messages,
            committed = update.committed,
            nextTimeoutAt = update.nextTimeoutAt,
            wasSubmitRefused = false,
        )
    }

    // Makes a snapshot of [event]'s state as of the last entry applied, and drops what libraft drops of the log.
    private fun takeSnapshot(event: RaftEvent.SnapshotTaken): RaftUpdate {
        if (applied == snapshot?.index || applied < logStart) return NOTHING_TO_DO
        val taken = Snapshot(applied, entryAt(applied).term, configurationIndex, configuration, event.state)
        val update = drive(event.now) {
            it.type = RAFT_SNAPSHOT
            fillMetadata(it.snapshot.metadata, taken)
            it.snapshot.trailing = snapshotKeep.toUInt()
        }
        snapshot = taken
        val logFrom = maxOf(logStart, applied - snapshotKeep + 1)
        log.subList(0, (logFrom - logStart).toInt()).clear()
        logStart = logFrom
        return update.withSnapshotToPersist(SnapshotToWrite(taken, logFrom))
    }

    // The snapshot the leader sent is written: libraft takes it as committed, and the log starts after it.
    private fun finishInstalling(event: RaftEvent.SnapshotPersisted): RaftUpdate {
        val installed = installing ?: return NOTHING_TO_DO
        installing = null
        takeAsApplied(installed)
        return drive(event.now) {
            it.type = RAFT_PERSISTED_SNAPSHOT
            fillMetadata(it.persisted_snapshot.metadata, installed)
            it.persisted_snapshot.offset = 0u
            it.persisted_snapshot.last = true
        }
    }

    private fun takeAsApplied(taken: Snapshot) {
        snapshot = taken
        applied = taken.index
        configurationIndex = taken.configurationIndex
        configuration = taken.configuration
    }

    // Writes the metadata of [taken] for libraft, whose configuration libraft takes as its own and frees.
    private fun fillMetadata(metadata: raft_snapshot_metadata, taken: Snapshot) {
        metadata.index = taken.index.toULong()
        metadata.term = taken.term.toULong()
        metadata.configuration_index = taken.configurationIndex.toULong()
        decodeConfigurationInto(taken.configuration, metadata.configuration)
    }

    // The time asked for has passed, so a new one is always given. libraft doesn't say one when a leader only sends a
    // snapshot, and its time is then already past; it is called again a heartbeat later, as its own driver ticks.
    private fun passTime(now: Duration): RaftUpdate {
        val update = drive(now) { it.type = RAFT_TIMEOUT }
        val asked = raft_timeout(server.ptr).toLong().milliseconds
        return update.withNextTimeoutAt(if (asked > now) asked else now + heartbeat)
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
        val snapshotToInstall = if (has(RAFT_UPDATE_SNAPSHOT)) takeInstalling(update) else null
        val messages = if (has(RAFT_UPDATE_MESSAGES)) {
            (0 until update.messages.n.toInt()).mapNotNull { i ->
                val message = checkNotNull(update.messages.batch)[i]
                MessageCodec.encode(message, ::entryAt, snapshot)?.let { Outgoing(NodeId(message.server_id.toLong()), it) }
            }
        } else emptyList()
        val committed = if (has(RAFT_UPDATE_COMMIT_INDEX)) takeCommitted() else emptyList()
        val nextTimeoutAt = if (has(RAFT_UPDATE_TIMEOUT)) raft_timeout(server.ptr).toLong().milliseconds else null
        val isSnapshotDue = applied - (snapshot?.index ?: 0L) >= snapshotEvery && installing == null
        return RaftUpdate(
            termAndVote, entries, messages, committed, nextTimeoutAt, wasSubmitRefused = false,
            isSnapshotDue = isSnapshotDue, snapshotToInstall = snapshotToInstall,
        )
    }

    // Copies the snapshot that the leader sent, which libraft hands over, and empties the log's copy, as libraft does.
    private fun takeInstalling(update: raft_update): SnapshotToWrite {
        val metadata = update.snapshot.metadata
        val chunk = update.snapshot.chunk
        val state = chunk.base?.reinterpret<ByteVar>()?.readBytes(chunk.len.toInt()) ?: ByteArray(0)
        raft_free(chunk.base)
        val sent = Snapshot(
            metadata.index.toLong(), metadata.term.toLong(), metadata.configuration_index.toLong(),
            encodeConfiguration(metadata.configuration), state,
        )
        raft_configuration_close(metadata.configuration.ptr)
        installing = sent
        log.clear()
        logStart = sent.index + 1
        return SnapshotToWrite(sent, logFrom = logStart)
    }

    private fun entryAt(index: Long): LogEntry = log[(index - logStart).toInt()]

    // Copies the entries to write and makes them the end of the log's copy; libraft hands the batch over.
    private fun takeEntries(update: raft_update): EntriesToPersist {
        val first = update.entries.index.toLong()
        val batch = checkNotNull(update.entries.batch)
        val taken = List(update.entries.n.toInt()) { logEntryAt(batch, it) }
        raft_free(batch.pointed.batch)
        while (logStart + log.size > first) log.removeLast()
        log += taken
        return EntriesToPersist(first, taken)
    }

    // The configuration applied last is kept, as the next snapshot holds it.
    private fun takeCommitted(): List<ByteArray> {
        val commit = raft_commit_index(server.ptr).toLong()
        val commands = ArrayList<ByteArray>()
        for (index in applied + 1..commit) {
            val entry = entryAt(index)
            when (entry.kind) {
                EntryKind.COMMAND -> commands += entry.bytes
                EntryKind.CONFIGURATION -> {
                    configurationIndex = index
                    configuration = entry.bytes
                }
                EntryKind.BARRIER -> {}
            }
        }
        applied = maxOf(applied, commit)
        return commands
    }

    // The first entry of a new cluster: its members, all voters, each by the number that is also its address.
    private fun configurationBytes(): ByteArray = memScoped {
        val configuration = alloc<raft_configuration>()
        raft_configuration_init(configuration.ptr)
        for (voter in voters) {
            check(raft_configuration_add(configuration.ptr, voter.number.toULong(), voter.number.toString(), RAFT_VOTER.convert()) == 0)
        }
        val bytes = encodeConfiguration(configuration)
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

        fun RaftUpdate.withSnapshotToPersist(toWrite: SnapshotToWrite) = RaftUpdate(
            termAndVote, entries, messages, committed, nextTimeoutAt, wasSubmitRefused, isSnapshotDue = false,
            snapshotToPersist = toWrite, snapshotToInstall = snapshotToInstall,
        )

        fun RaftUpdate.withNextTimeoutAt(at: Duration) = RaftUpdate(
            termAndVote, entries, messages, committed, at, wasSubmitRefused, isSnapshotDue, snapshotToPersist, snapshotToInstall,
        )
    }
}
