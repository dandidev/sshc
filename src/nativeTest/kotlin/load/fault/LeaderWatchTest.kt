package io.github.dandidev.sshc.load.fault

import io.github.dandidev.sshc.cluster.leaderNoteOf
import io.github.dandidev.sshc.node.NodeId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LeaderWatchTest {
    private val watch = LeaderWatch(3)
    private val all = setOf(1, 2, 3)

    // A line of node [node]'s log as the program writes it, the note among the other columns.
    private fun tell(node: Int, leader: Int) = watch.see(node, "2026-12-07T10:00:00Z\tINFO\tcluster\t${leaderNoteOf(NodeId(leader.toLong()))}")

    @Test
    fun `a node is the leader once more than half of all the nodes name it`() {
        tell(1, 1)
        assertNull(watch.leaderOrNull(all), "one of three is not more than half")
        tell(2, 1)
        assertEquals(1, watch.leaderOrNull(all))
    }

    @Test
    fun `a leader that does not run is none and the next one is found when the others name it`() {
        listOf(1, 2, 3).forEach { tell(it, 1) }
        watch.forget(1)
        assertNull(watch.leaderOrNull(setOf(2, 3)), "the others still name the killed one")
        tell(2, 3)
        tell(3, 3)
        assertEquals(3, watch.leaderOrNull(setOf(2, 3)))
    }

    @Test
    fun `a node started again hears the cluster once it tells a leader`() {
        tell(2, 1)
        watch.forget(2)
        assertFalse(watch.hearsCluster(2))
        watch.see(2, "listening on :22223")
        assertFalse(watch.hearsCluster(2))
        tell(2, 1)
        assertTrue(watch.hearsCluster(2))
    }
}
