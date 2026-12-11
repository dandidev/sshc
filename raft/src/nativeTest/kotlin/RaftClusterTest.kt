package io.github.dandidev.sshc.raft

import io.github.dandidev.sshc.node.NodeId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private fun command(text: String): ByteArray = text.encodeToByteArray()

private fun applied(vararg texts: String): List<List<Byte>> = texts.map { it.encodeToByteArray().toList() }

/** Three nodes of one cluster, in a simulated network with a disk each. */
class RaftClusterTest {
    private val cluster = SimulatedCluster(listOf(1, 2, 3))

    @AfterTest
    fun closeCluster() {
        cluster.close()
    }

    private fun electLeader(): Long {
        cluster.startAll()
        cluster.runUntil("a leader") { cluster.leaderOrNull() != null }
        return assertNotNull(cluster.leaderOrNull()).number
    }

    private fun commitEverywhere(leader: Long, vararg texts: String, among: List<Long> = listOf(1, 2, 3)) {
        texts.forEach { assertTrue(cluster.submit(leader, command(it)), "the leader turned down $it") }
        cluster.runUntil("${texts.toList()} applied on $among") { among.all { cluster.appliedBy(it) == applied(*texts) } }
    }

    @Test
    fun `a leader is elected and the others are followers who know it`() {
        val leader = electLeader()
        cluster.runUntil("every node knows the leader") { listOf(1L, 2L, 3L).all { cluster.leaderKnownBy(it) == NodeId(leader) } }
    }

    // The longest a leader of [cluster] said it would wait until it is due again, over a second of its heartbeats.
    private fun longestDueIn(cluster: SimulatedCluster): Duration {
        cluster.startAll()
        cluster.runUntil("a leader") { cluster.leaderOrNull() != null }
        val leader = assertNotNull(cluster.leaderOrNull()).number
        val dueIn = mutableListOf<Duration>()
        val end = cluster.now + 1.seconds
        cluster.runUntil("a second of heartbeats") {
            cluster.timeoutAtOf(leader)?.let { dueIn += it - cluster.now }
            cluster.now >= end
        }
        return dueIn.max()
    }

    @Test
    fun `a leader sends its heartbeat at least every 50 ms so that followers learn soon what is committed`() {
        val longest = longestDueIn(cluster)
        assertTrue(longest <= 50.milliseconds, "the leader was due up to $longest later")
    }

    @Test
    fun `a leader sends its heartbeat as often as it is told`() {
        val quick = SimulatedCluster(listOf(1, 2, 3), heartbeat = 20.milliseconds)
        try {
            val longest = longestDueIn(quick)
            assertTrue(longest <= 20.milliseconds, "the leader was due up to $longest later")
        } finally {
            quick.close()
        }
    }

    @Test
    fun `commands given to the leader are applied on every node in the order given`() {
        val leader = electLeader()
        commitEverywhere(leader, "one", "two", "three")
    }

    @Test
    fun `a command given to a follower is turned down`() {
        val leader = electLeader()
        val follower = listOf(1L, 2L, 3L).first { it != leader }
        assertFalse(cluster.submit(follower, command("no")))
    }

    @Test
    fun `when the leader stops another is elected and commands go on`() {
        val first = electLeader()
        commitEverywhere(first, "one")
        cluster.stop(first)
        cluster.runUntil("another leader") { cluster.leaderOrNull()?.number.let { it != null && it != first } }
        val second = assertNotNull(cluster.leaderOrNull()).number
        assertNotEquals(first, second)
        assertTrue(cluster.submit(second, command("two")))
        val others = listOf(1L, 2L, 3L).filter { it != first }
        cluster.runUntil("two on the two that run") { others.all { cluster.appliedBy(it) == applied("one", "two") } }
    }

    @Test
    fun `a node that is alone commits nothing`() {
        val first = electLeader()
        commitEverywhere(first, "one")
        val others = listOf(1L, 2L, 3L).filter { it != first }
        others.forEach(cluster::stop)
        assertTrue(cluster.submit(first, command("lost")))
        assertFailsWith<IllegalStateException> { cluster.runUntil("two applied on the lone node", limit = 10.seconds) { cluster.appliedBy(first).size == 2 } }
        assertEquals(applied("one"), cluster.appliedBy(first))
    }

    @Test
    fun `a node restarted from its disk catches up and applies all in order`() {
        val leader = electLeader()
        val follower = listOf(1L, 2L, 3L).first { it != leader }
        commitEverywhere(leader, "one", "two")
        cluster.stop(follower)
        val others = listOf(1L, 2L, 3L).filter { it != follower }
        commitEverywhereAmong(leader, others, "one", "two", "three")
        cluster.restart(follower)
        cluster.runUntil("the restarted node applied all three") { cluster.appliedBy(follower) == applied("one", "two", "three") }
    }

    @Test
    fun `a whole cluster that stops and starts again keeps its commands and its terms and goes on`() {
        val leader = electLeader()
        commitEverywhere(leader, "one", "two")
        val term = cluster.termOf(leader)
        listOf(1L, 2L, 3L).forEach(cluster::stop)
        listOf(1L, 2L, 3L).forEach(cluster::restart)
        cluster.runUntil("a leader again") { cluster.leaderOrNull() != null }
        val again = assertNotNull(cluster.leaderOrNull()).number
        assertTrue(cluster.termOf(again) > term, "the term went back")
        assertTrue(cluster.submit(again, command("three")))
        cluster.runUntil("all three applied on every node") { listOf(1L, 2L, 3L).all { cluster.appliedBy(it) == applied("one", "two", "three") } }
    }

    @Test
    fun `a node cut off from the others commits nothing and catches up once the network is joined`() {
        val leader = electLeader()
        commitEverywhere(leader, "one")
        val others = listOf(1L, 2L, 3L).filter { it != leader }
        cluster.partition(listOf(leader), others)
        cluster.runUntil("a leader among the others") { cluster.leaderOrNull()?.number in others }
        val second = assertNotNull(cluster.leaderOrNull()).number
        assertTrue(cluster.submit(second, command("two")))
        cluster.runUntil("two on the others") { others.all { cluster.appliedBy(it) == applied("one", "two") } }
        assertEquals(applied("one"), cluster.appliedBy(leader), "the cut-off node applied nothing more")
        cluster.heal()
        cluster.runUntil("two on the node cut off") { cluster.appliedBy(leader) == applied("one", "two") }
    }

    @Test
    fun `a network that loses every other message still elects a leader and commits`() {
        SimulatedCluster(listOf(1, 2, 3), network = NetworkFaults(lossRate = 0.5), random = kotlin.random.Random(3)).let { lossy ->
            try {
                lossy.startAll()
                lossy.runUntil("a leader", limit = 60.seconds) { lossy.leaderOrNull() != null }
                lossy.submit(assertNotNull(lossy.leaderOrNull()).number, command("one"))
                lossy.runUntil("one everywhere", limit = 60.seconds) { listOf(1L, 2L, 3L).all { lossy.appliedBy(it) == applied("one") } }
                assertTrue(lossy.lostMessages > 0, "no message was lost")
            } finally {
                lossy.close()
            }
        }
    }

    private fun commitEverywhereAmong(leader: Long, among: List<Long>, vararg texts: String) {
        val newOnes = texts.drop(cluster.appliedBy(among.first()).size)
        newOnes.forEach { assertTrue(cluster.submit(leader, command(it))) }
        cluster.runUntil("${texts.toList()} applied on $among") { among.all { cluster.appliedBy(it) == applied(*texts) } }
    }
}
