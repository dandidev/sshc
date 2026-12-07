@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.raft.behaviour

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.set
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import libraft.RAFT_APPEND_ENTRIES_RESULT
import libraft.RAFT_CHANGE
import libraft.RAFT_COMMAND
import libraft.RAFT_INSTALL_SNAPSHOT
import libraft.RAFT_PERSISTED_ENTRIES
import libraft.RAFT_PERSISTED_SNAPSHOT
import libraft.RAFT_RECEIVE
import libraft.RAFT_REQUEST_VOTE_RESULT
import libraft.RAFT_SNAPSHOT
import libraft.RAFT_START
import libraft.RAFT_SUBMIT
import libraft.RAFT_TIMEOUT
import libraft.RAFT_UPDATE_ENTRIES
import libraft.RAFT_UPDATE_MESSAGES
import libraft.RAFT_UPDATE_SNAPSHOT
import libraft.RAFT_UPDATE_TIMEOUT
import libraft.RAFT_VOTER
import libraft.raft
import libraft.raft_buffer
import libraft.raft_close
import libraft.raft_configuration
import libraft.raft_configuration_add
import libraft.raft_configuration_close
import libraft.raft_configuration_encode
import libraft.raft_configuration_init
import libraft.raft_entry
import libraft.raft_event
import libraft.raft_free
import libraft.raft_init
import libraft.raft_malloc
import libraft.raft_message
import libraft.raft_server
import libraft.raft_snapshot_metadata
import libraft.raft_step
import libraft.raft_timeout
import libraft.raft_update
import platform.posix.memset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val SELF = 1uL

// The three voters 1, 2 and 3, in memory that raft_malloc made, as libraft frees it.
private fun threeVoters(configuration: raft_configuration) {
    raft_configuration_init(configuration.ptr)
    for (id in 1..3) check(raft_configuration_add(configuration.ptr, id.toULong(), "$id", RAFT_VOTER.convert()) == 0)
}

/** A message a step gave to send: its type and its receiver. */
private data class Sent(val type: UInt, val to: ULong)

/** What a step said: its flags and its messages, read while libraft still holds them. */
private class Said(val flags: UInt, val messages: List<Sent>)

/** What `raft_step` does with snapshots, which the module counts on: whose memory is whose, and what time it asks for. */
class LibRaftStepSnapshotTest {
    private val server = nativeHeap.alloc<raft>().also {
        memset(it.ptr, 0, sizeOf<raft>().convert())
        check(raft_init(it.ptr, null, null, SELF, "$SELF") == 0)
    }

    @AfterTest
    fun close() {
        raft_close(server.ptr, null)
        nativeHeap.free(server.rawPtr)
    }

    // Steps libraft with the event [fill] makes at [now], hands [inspect] the update, and returns what it said.
    private fun step(now: ULong, inspect: (raft_update) -> Unit = {}, fill: (raft_event) -> Unit): Said = memScoped {
        val event = alloc<raft_event>()
        val update = alloc<raft_update>()
        memset(event.ptr, 0, sizeOf<raft_event>().convert())
        memset(update.ptr, 0, sizeOf<raft_update>().convert())
        event.time = now
        event.capacity = 1000u
        fill(event)
        check(raft_step(server.ptr, event.ptr, update.ptr) == 0) { "libraft refused the event" }
        inspect(update)
        val messages = List(update.messages.n.toInt()) {
            val message = checkNotNull(update.messages.batch)[it]
            Sent(message.type, message.server_id)
        }
        if (update.flags and RAFT_UPDATE_ENTRIES.convert() != 0u) raft_free(checkNotNull(update.entries.batch).pointed.batch)
        Said(update.flags, messages)
    }

    // Starts the node on a log that holds only the cluster's first entry, the configuration.
    private fun startNew() {
        val entries = checkNotNull(raft_malloc(sizeOf<raft_entry>().convert())).reinterpret<raft_entry>()
        memScoped {
            val configuration = alloc<raft_configuration>()
            threeVoters(configuration)
            val buffer = alloc<raft_buffer>()
            check(raft_configuration_encode(configuration.ptr, buffer.ptr) == 0)
            raft_configuration_close(configuration.ptr)
            entries[0].term = 1u
            entries[0].type = RAFT_CHANGE
            entries[0].buf.base = buffer.base
            entries[0].buf.len = buffer.len
            entries[0].batch = buffer.base
        }
        step(0u) {
            it.type = RAFT_START
            it.start.term = 1u
            it.start.start_index = 1u
            it.start.entries = entries
            it.start.n_entries = 1u
        }
        raft_free(entries[0].batch)
        raft_free(entries)
    }

    private fun receive(now: ULong, from: ULong, fill: (raft_message) -> Unit, inspect: (raft_update) -> Unit = {}): Said = memScoped {
        val message = alloc<raft_message>()
        memset(message.ptr, 0, sizeOf<raft_message>().convert())
        message.server_id = from
        message.server_address = addressOf(from)
        fill(message)
        step(now, inspect) {
            it.type = RAFT_RECEIVE
            it.receive.message = message.ptr
        }
    }

    // The address of node [id] as libraft takes it, the number as text, which lives as long as the scope.
    private fun MemScope.addressOf(id: ULong): CPointer<ByteVar> {
        val text = "$id".encodeToByteArray()
        val memory = allocArray<ByteVar>(text.size + 1)
        text.forEachIndexed { i, byte -> memory[i] = byte }
        memory[text.size] = 0
        return memory
    }

    @Test
    fun `the configuration of a snapshot that a node starts from is taken by libraft as it is`() {
        memScoped {
            val metadata = alloc<raft_snapshot_metadata>()
            memset(metadata.ptr, 0, sizeOf<raft_snapshot_metadata>().convert())
            metadata.index = 50u
            metadata.term = 2u
            metadata.configuration_index = 1u
            threeVoters(metadata.configuration)
            val given = metadata.configuration.servers
            step(0u) {
                it.type = RAFT_START
                it.start.term = 2u
                it.start.metadata = metadata.ptr
                it.start.start_index = 51u
            }
            // The same array, not a copy: libraft frees it, and the caller must not.
            assertEquals(given, server.configuration.servers)
        }
    }

    @Test
    fun `an InstallSnapshot hands its data and configuration to the update and the persisted snapshot gives the configuration back`() {
        startNew()
        val data = checkNotNull(raft_malloc(8u))
        var chunk: COpaquePointer? = null
        var givenServers: CPointer<raft_server>? = null
        val metadata = nativeHeap.alloc<raft_snapshot_metadata>()
        val said = receive(10u, from = 2u, fill = { message ->
            message.type = RAFT_INSTALL_SNAPSHOT
            val m = message.install_snapshot
            m.term = 2u
            m.last_index = 50u
            m.last_term = 2u
            m.conf_index = 1u
            threeVoters(m.conf)
            givenServers = m.conf.servers
            m.data.base = data
            m.data.len = 8u
        }, inspect = { update ->
            chunk = update.snapshot.chunk.base
            metadata.index = update.snapshot.metadata.index
            metadata.term = update.snapshot.metadata.term
            metadata.configuration_index = update.snapshot.metadata.configuration_index
            metadata.configuration.servers = update.snapshot.metadata.configuration.servers
            metadata.configuration.n = update.snapshot.metadata.configuration.n
        })
        assertTrue(said.flags and RAFT_UPDATE_SNAPSHOT.convert() != 0u, "no snapshot to write")
        assertEquals(data, chunk, "the data is not the buffer that came")
        assertEquals(givenServers, metadata.configuration.servers, "the configuration is not the one that came")
        raft_free(chunk)
        step(11u) {
            it.type = RAFT_PERSISTED_SNAPSHOT
            it.persisted_snapshot.metadata.index = metadata.index
            it.persisted_snapshot.metadata.term = metadata.term
            it.persisted_snapshot.metadata.configuration_index = metadata.configuration_index
            it.persisted_snapshot.metadata.configuration.servers = metadata.configuration.servers
            it.persisted_snapshot.metadata.configuration.n = metadata.configuration.n
            it.persisted_snapshot.last = true
        }
        assertEquals(givenServers, server.configuration.servers, "libraft holds a copy, so the one given leaks")
        nativeHeap.free(metadata.rawPtr)
    }

    // The leader takes a snapshot that drops its whole log; node 3, which has nothing, is due a heartbeat when node 2
    // isn't, and neither has answered since the last check: on that timeout the leader only sends node 3 the snapshot,
    // and doesn't say that the time it asks for has moved, though the one it asked for has passed.
    @Test
    fun `a leader that only sends a snapshot on a timeout without a majority heard does not say its time moved`() {
        startNew()
        step(3000u) { it.type = RAFT_TIMEOUT } // a candidate
        receive(3001u, from = 2u, fill = { message ->
            message.type = RAFT_REQUEST_VOTE_RESULT
            message.request_vote_result.term = 2u
            message.request_vote_result.vote_granted = true
        })
        check(server.state.toUInt() == libraft.raft_state.RAFT_LEADER.value) { "not the leader" }
        val index = submitAndCommit(3002u)
        memScoped {
            step(3005u) {
                it.type = RAFT_SNAPSHOT
                it.snapshot.metadata.index = index
                it.snapshot.metadata.term = 2u
                it.snapshot.metadata.configuration_index = 1u
                threeVoters(it.snapshot.metadata.configuration)
                it.snapshot.trailing = 0u
            }
        }
        // Node 3 has nothing: it turns down the heartbeat after entry 1, and is sent the snapshot.
        val first = receive(3010u, from = 3u, fill = { message ->
            message.type = RAFT_APPEND_ENTRIES_RESULT
            message.append_entries_result.term = 2u
            message.append_entries_result.rejected = 1u
            message.append_entries_result.last_log_index = 0u
        })
        assertEquals(listOf(Sent(RAFT_INSTALL_SNAPSHOT, to = 3u)), first.messages)
        step(3102u) { it.type = RAFT_TIMEOUT } // both have spoken since the leader was elected: a check that passes
        submit(3150u) // node 2 is sent an entry, so it is not due at the next tick, and doesn't answer
        val tick = step(3202u) { it.type = RAFT_TIMEOUT }
        assertEquals(listOf(Sent(RAFT_INSTALL_SNAPSHOT, to = 3u)), tick.messages, "the tick sent more than the snapshot")
        assertEquals(0u, tick.flags and RAFT_UPDATE_TIMEOUT.convert(), "libraft said its time moved, to ${raft_timeout(server.ptr)}")
    }

    // Submits a command, writes it, and has node 2 take it, which commits it; returns its index.
    private fun submitAndCommit(now: ULong): ULong {
        val index = submit(now)
        receive(now + 2u, from = 2u, fill = { message ->
            message.type = RAFT_APPEND_ENTRIES_RESULT
            message.append_entries_result.term = 2u
            message.append_entries_result.last_log_index = index
        })
        return index
    }

    // Submits a command and writes it; returns its index.
    private fun submit(now: ULong): ULong {
        val entries = checkNotNull(raft_malloc(sizeOf<raft_entry>().convert())).reinterpret<raft_entry>()
        val batch = checkNotNull(raft_malloc(1u))
        entries[0].term = 2u
        entries[0].type = RAFT_COMMAND
        entries[0].buf.base = batch
        entries[0].buf.len = 1u
        entries[0].batch = batch
        var index = 0uL
        step(now, inspect = { update -> index = update.entries.index }) {
            it.type = RAFT_SUBMIT
            it.submit.entries = entries
            it.submit.n = 1u
        }
        raft_free(entries)
        step(now + 1u) {
            it.type = RAFT_PERSISTED_ENTRIES
            it.persisted_entries.index = index
        }
        return index
    }
}
