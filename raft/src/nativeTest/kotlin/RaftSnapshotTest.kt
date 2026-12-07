package io.github.dandidev.sshc.raft

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val EVERY = 10L
private const val KEEP = 5L

private fun texts(range: IntRange) = range.map { "c$it" }

private fun applied(texts: List<String>): List<List<Byte>> = texts.map { it.encodeToByteArray().toList() }

/** Three nodes that take a snapshot every [EVERY] entries and keep [KEEP] before it, in a simulated network. */
class RaftSnapshotTest {
    private val cluster = SimulatedCluster(listOf(1, 2, 3), snapshotEvery = EVERY, snapshotKeep = KEEP)
    private val all = listOf(1L, 2L, 3L)

    @AfterTest
    fun closeCluster() {
        cluster.close()
    }

    private fun electLeader(): Long {
        cluster.startAll()
        cluster.runUntil("a leader") { cluster.leaderOrNull() != null }
        return assertNotNull(cluster.leaderOrNull()).number
    }

    private fun commit(leader: Long, texts: List<String>, among: List<Long>, before: List<String> = emptyList()) {
        for (text in texts) {
            assertTrue(cluster.submit(leader, text.encodeToByteArray()), "the leader turned down $text")
            cluster.runUntil("$text applied on $among") { among.all { cluster.appliedBy(it).lastOrNull() == text.encodeToByteArray().toList() } }
        }
        among.forEach { assertEquals(applied(before + texts), cluster.appliedBy(it), "node $it") }
    }

    @Test
    fun `a node takes a snapshot every so many entries and its log keeps only the last ones before it`() {
        val leader = electLeader()
        commit(leader, texts(1..25), all)
        all.forEach(cluster::stop)
        for (id in all) {
            val saved = assertNotNull(cluster.savedBy(id))
            val snapshot = assertNotNull(saved.snapshot, "node $id has no snapshot")
            assertTrue(snapshot.index > EVERY, "node $id took its snapshot at ${snapshot.index}")
            assertEquals(snapshot.index - KEEP + 1, saved.firstIndex, "where the log of node $id starts")
            assertEquals(saved.firstIndex + saved.entries.size - 1 >= snapshot.index, true, "node $id lost entries after its snapshot")
        }
    }

    @Test
    fun `a cluster restarted after a snapshot has every command and goes on`() {
        val leader = electLeader()
        commit(leader, texts(1..25), all)
        all.forEach(cluster::stop)
        all.forEach(cluster::restart)
        cluster.runUntil("every node applied what it had") { all.all { cluster.appliedBy(it) == applied(texts(1..25)) } }
        cluster.runUntil("a leader again") { cluster.leaderOrNull() != null }
        commit(assertNotNull(cluster.leaderOrNull()).number, texts(26..27), all, before = texts(1..25))
    }

    @Test
    fun `a node that was down while the log moved past it is sent the snapshot and catches up`() {
        val leader = electLeader()
        val follower = all.first { it != leader }
        commit(leader, texts(1..3), all)
        cluster.stop(follower)
        commit(leader, texts(4..33), all - follower, before = texts(1..3))
        cluster.restart(follower)
        cluster.runUntil("the restarted node applied all") { cluster.appliedBy(follower) == applied(texts(1..33)) }
        assertEquals(1, cluster.installsBy(follower))
        commit(leader, texts(34..35), all, before = texts(1..33))
    }

    @Test
    fun `a node that started from its snapshot takes the next one`() {
        val leader = electLeader()
        commit(leader, texts(1..15), all)
        all.forEach(cluster::stop)
        val first = all.associateWith { assertNotNull(assertNotNull(cluster.savedBy(it)).snapshot).index }
        all.forEach(cluster::restart)
        cluster.runUntil("a leader again") { cluster.leaderOrNull() != null }
        commit(assertNotNull(cluster.leaderOrNull()).number, texts(16..40), all, before = texts(1..15))
        all.forEach(cluster::stop)
        for (id in all) {
            val saved = assertNotNull(cluster.savedBy(id))
            val snapshot = assertNotNull(saved.snapshot)
            assertTrue(snapshot.index > first.getValue(id), "node $id kept its snapshot at ${snapshot.index}")
            assertEquals(snapshot.index - KEEP + 1, saved.firstIndex, "where the log of node $id starts")
        }
        all.forEach(cluster::restart)
        cluster.runUntil("every node applied what it had") { all.all { cluster.appliedBy(it) == applied(texts(1..40)) } }
    }

    @Test
    fun `a leader that started from its snapshot sends it to a node behind`() {
        val leader = electLeader()
        val behind = all.first { it != leader }
        val others = all - behind
        commit(leader, texts(1..3), all)
        cluster.stop(behind)
        commit(leader, texts(4..33), others, before = texts(1..3))
        others.forEach(cluster::stop)
        others.forEach(cluster::restart)
        cluster.runUntil("a leader among the others") { cluster.leaderOrNull() != null }
        cluster.restart(behind)
        cluster.runUntil("the node behind applied all") { cluster.appliedBy(behind) == applied(texts(1..33)) }
        assertEquals(1, cluster.installsBy(behind))
        commit(assertNotNull(cluster.leaderOrNull()).number, texts(34..35), all, before = texts(1..33))
    }
}
