package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.node.NodeId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val SILENCE = 10.seconds

/** The watch over silence on a clock of its own: which peers the leader gives up, and when a node is cut off. */
class SilenceWatchTest {
    private var now = Duration.ZERO
    private val watch = SilenceWatch(peers = listOf(NodeId(2), NodeId(3)), silence = SILENCE, clock = { now })

    private fun leading() = watch.noteLeadership(isLeader = true, hasLeader = true)

    private fun following() = watch.noteLeadership(isLeader = false, hasLeader = true)

    @Test
    fun `a leader gives up a peer silent for the silence and not before`() {
        leading()
        now = SILENCE - 1.seconds
        watch.heard(NodeId(3))
        assertEquals(emptyList(), watch.takeLost())
        now = SILENCE
        assertEquals(listOf(NodeId(2)), watch.takeLost())
    }

    @Test
    fun `a peer given up is given up once until it is heard again`() {
        leading()
        now = SILENCE
        assertEquals(listOf(NodeId(2), NodeId(3)), watch.takeLost())
        now += SILENCE
        assertEquals(emptyList(), watch.takeLost())
        watch.heard(NodeId(2))
        now += SILENCE
        assertEquals(listOf(NodeId(2)), watch.takeLost())
    }

    @Test
    fun `a node that is not the leader gives no one up`() {
        following()
        now = SILENCE * 3
        following()
        assertEquals(emptyList(), watch.takeLost())
    }

    @Test
    fun `a new leader counts the silence from its election`() {
        following()
        now = SILENCE * 2
        leading()
        assertEquals(emptyList(), watch.takeLost())
        now += SILENCE
        assertEquals(listOf(NodeId(2), NodeId(3)), watch.takeLost())
    }

    @Test
    fun `a node is cut off once it has known of no leader for the silence`() {
        now = 1.seconds
        following()
        watch.noteLeadership(isLeader = false, hasLeader = false)
        now = SILENCE
        assertFalse(watch.isCutOff)
        now = 1.seconds + SILENCE
        assertTrue(watch.isCutOff)
    }

    @Test
    fun `a node that never knew a leader is cut off the silence after the watch began`() {
        now = SILENCE
        assertTrue(watch.isCutOff)
    }

    @Test
    fun `what is due is the next peer to give up for a leader and the cut off for a node with no leader`() {
        leading()
        now = 3.seconds
        leading()
        watch.heard(NodeId(2))
        watch.heard(NodeId(3))
        assertEquals(3.seconds + SILENCE, watch.dueAt())
        watch.noteLeadership(isLeader = false, hasLeader = false)
        assertEquals(3.seconds + SILENCE, watch.dueAt())
        following()
        assertNull(watch.dueAt())
    }
}
