package io.github.dandidev.sshc.raft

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
}
