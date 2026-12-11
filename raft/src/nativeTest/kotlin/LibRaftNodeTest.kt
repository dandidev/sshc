package io.github.dandidev.sshc.raft

import io.github.dandidev.sshc.codec.ByteWriter
import io.github.dandidev.sshc.node.NodeId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** One node of its own, and one of a cluster of three that nothing answers. */
class LibRaftNodeTest {
    private val nodes = mutableListOf<RaftNode>()

    private fun node(id: Long, vararg voters: Long): RaftNode =
        RaftNode.create(NodeId(id), voters.map(::NodeId), seed = id.toInt()).also { nodes += it }

    @AfterTest
    fun closeNodes() {
        nodes.forEach { it.close() }
    }

    @Test
    fun `a new node on an empty disk is told to write the cluster's first entry and the first term`() {
        val update = node(1, 1, 2, 3).step(RaftEvent.Start(Duration.ZERO, saved = null))
        assertEquals(1L, update.termAndVote?.term)
        assertNull(update.termAndVote?.votedFor)
        val entries = assertNotNull(update.entries)
        assertEquals(1L, entries.firstIndex)
        assertEquals(listOf(EntryKind.CONFIGURATION), entries.entries.map { it.kind })
        assertNotNull(update.nextTimeoutAt)
    }

    @Test
    fun `a node that is the only voter is the leader at once and takes a command`() {
        val node = node(1, 1)
        node.step(RaftEvent.Start(Duration.ZERO, saved = null))
        assertTrue(node.isLeader)
        assertEquals(NodeId(1), node.leader)
        val update = node.step(RaftEvent.Submit(10.milliseconds, byteArrayOf(7)))
        assertFalse(update.wasSubmitRefused)
        val entries = assertNotNull(update.entries)
        assertEquals(listOf(EntryKind.COMMAND), entries.entries.map { it.kind })
        assertContentEquals(byteArrayOf(7), entries.entries.single().bytes)
        val done = node.step(RaftEvent.Persisted(11.milliseconds, entries.firstIndex + entries.entries.size - 1))
        assertEquals(1, done.committed.size)
        assertContentEquals(byteArrayOf(7), done.committed.single())
    }

    @Test
    fun `a node that is not the leader turns a command down`() {
        val node = node(1, 1, 2, 3)
        node.step(RaftEvent.Start(Duration.ZERO, saved = null))
        assertFalse(node.isLeader)
        assertNull(node.leader)
        val update = node.step(RaftEvent.Submit(10.milliseconds, byteArrayOf(1)))
        assertTrue(update.wasSubmitRefused)
        assertNull(update.entries)
    }

    @Test
    fun `a damaged message is dropped`() {
        val node = node(1, 1, 2, 3)
        node.step(RaftEvent.Start(Duration.ZERO, saved = null))
        val update = node.step(RaftEvent.Received(10.milliseconds, NodeId(2), byteArrayOf(99, 1, 2)))
        assertTrue(update.messages.isEmpty())
        assertNull(update.termAndVote)
    }

    @Test
    fun `a node restarted with a vote in a term does not vote again in it for another`() {
        val first = node(1, 1, 2, 3).step(RaftEvent.Start(Duration.ZERO, saved = null))
        val saved = SavedState(term = 5, votedFor = NodeId(2), entries = assertNotNull(first.entries).entries)
        val node = node(1, 1, 2, 3)
        node.step(RaftEvent.Start(Duration.ZERO, saved))
        val vote = ByteWriter().apply {
            byte(3) // a request for a vote
            byte(0)
            long(5) // term
            long(3) // candidate
            long(1) // last log index
            long(1) // last log term
            boolean(false)
            boolean(false)
        }.toByteArray()
        val reply = node.step(RaftEvent.Received(10.milliseconds, NodeId(3), vote)).messages.single()
        assertEquals(NodeId(3), reply.to)
        assertEquals(4, reply.bytes[0].toInt()) // a result of a vote
        assertEquals(0, reply.bytes[10].toInt(), "the vote was granted")
    }

    // An append from the leader 2 of term 2, which comes after the entry [prevIndex] and carries [entries] of term 2.
    private fun append(prevIndex: Long, commit: Long, vararg entries: String): ByteArray = ByteWriter().apply {
        byte(1) // an append
        byte(0)
        long(2) // term
        long(prevIndex)
        long(if (prevIndex == 2L) 2 else 1) // term of the entry before
        long(commit)
        int(entries.size)
        for (text in entries) {
            long(2)
            byte(EntryKind.COMMAND.ordinal)
            bytes(text.encodeToByteArray())
        }
    }.toByteArray()

    @Test
    fun `an entry that the new leader replaces is not the one that is applied`() {
        val first = node(1, 1, 2, 3).step(RaftEvent.Start(Duration.ZERO, saved = null))
        val old = LogEntry(1, EntryKind.COMMAND, "old".encodeToByteArray())
        val node = node(1, 1, 2, 3)
        node.step(RaftEvent.Start(Duration.ZERO, SavedState(1, null, assertNotNull(first.entries).entries + old)))
        val replaced = node.step(RaftEvent.Received(10.milliseconds, NodeId(2), append(prevIndex = 1, commit = 0, "new")))
        assertEquals(2L, assertNotNull(replaced.entries).firstIndex)
        node.step(RaftEvent.Persisted(11.milliseconds, 2))
        val applied = node.step(RaftEvent.Received(12.milliseconds, NodeId(2), append(prevIndex = 2, commit = 2))).committed
        assertEquals(listOf("new"), applied.map { it.decodeToString() })
    }

    // An InstallSnapshot from the leader 2 of term 2, of a snapshot at index [lastIndex] that holds [state].
    private fun installSnapshot(configuration: ByteArray, state: String, lastIndex: Long = 50): ByteArray = ByteWriter().apply {
        byte(6) // an InstallSnapshot
        byte(0)
        long(2) // term
        long(lastIndex)
        long(2) // last term
        long(1) // index of the configuration
        bytes(configuration)
        bytes(state.encodeToByteArray())
    }.toByteArray()

    @Test
    fun `a snapshot the leader sends is given to write and is then taken as applied`() {
        val node = node(1, 1, 2, 3)
        val first = node.step(RaftEvent.Start(Duration.ZERO, saved = null))
        val configuration = assertNotNull(first.entries).entries.single().bytes
        val update = node.step(RaftEvent.Received(10.milliseconds, NodeId(2), installSnapshot(configuration, "the club")))
        val toInstall = assertNotNull(update.snapshotToInstall)
        assertEquals(listOf(50L, 2L, 1L, 51L), listOf(toInstall.snapshot.index, toInstall.snapshot.term, toInstall.snapshot.configurationIndex, toInstall.logFrom))
        assertEquals("the club", toInstall.snapshot.state.decodeToString())
        assertContentEquals(configuration, toInstall.snapshot.configuration)
        val done = node.step(RaftEvent.SnapshotPersisted(11.milliseconds))
        assertTrue(done.committed.isEmpty(), "what the snapshot holds is applied again")
        val reply = done.messages.single()
        assertEquals(NodeId(2), reply.to)
        assertEquals(2, reply.bytes[0].toInt()) // a result of an append
        assertEquals(50L, (0..7).fold(0L) { acc, i -> acc or ((reply.bytes[18 + i].toLong() and 0xff) shl (8 * i)) }, "the last index told")
    }

    @Test
    fun `a snapshot whose configuration is damaged is dropped`() {
        val node = node(1, 1, 2, 3)
        node.step(RaftEvent.Start(Duration.ZERO, saved = null))
        val update = node.step(RaftEvent.Received(10.milliseconds, NodeId(2), installSnapshot(byteArrayOf(9, 9, 9), "the club")))
        assertNull(update.snapshotToInstall)
        assertTrue(update.messages.isEmpty())
    }

    @Test
    fun `a snapshot cut short is dropped`() {
        val node = node(1, 1, 2, 3)
        val configuration = assertNotNull(node.step(RaftEvent.Start(Duration.ZERO, saved = null)).entries).entries.single().bytes
        val whole = installSnapshot(configuration, "the club")
        val update = node.step(RaftEvent.Received(10.milliseconds, NodeId(2), whole.copyOf(whole.size - 1)))
        assertNull(update.snapshotToInstall)
        assertTrue(update.messages.isEmpty(), "the damaged snapshot was answered")
        assertNull(update.termAndVote, "a damaged message moved the term")
    }

    @Test
    fun `a snapshot at index 0 is dropped`() {
        val node = node(1, 1, 2, 3)
        val configuration = assertNotNull(node.step(RaftEvent.Start(Duration.ZERO, saved = null)).entries).entries.single().bytes
        val update = node.step(RaftEvent.Received(10.milliseconds, NodeId(2), installSnapshot(configuration, "the club", lastIndex = 0)))
        assertNull(update.snapshotToInstall)
        assertTrue(update.messages.isEmpty(), "the damaged snapshot was answered")
        assertNull(update.termAndVote, "a damaged message moved the term")
    }
}
