package io.github.dandidev.sshc.raft

import io.github.dandidev.sshc.node.NodeId
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val NODES = listOf(1L, 2L, 3L)
private val LONGEST_PAUSE = 1.seconds
private const val LAST_TRIES = 5
private val LAST_WAIT = 10.seconds

/** The faults of the network in a random run: one message in twenty lost, and up to 20 ms held up. */
private val RUN_NETWORK = NetworkFaults(lossRate = 0.05, extraDelay = 20.milliseconds)

/** What came of a random run: the [leaders] seen, as term and node, what every node [applied] at the end, or null if the
 * cluster did not come together again, and the rules of Raft's safety it [broke]. */
internal data class RunResult(val leaders: Set<Pair<Long, NodeId>>, val applied: List<List<Byte>>?, val broke: List<String>)

/**
 * One run of three simulated nodes for [length] of their time, every choice of which comes from [seed], so that a seed
 * gives the same run again: between pauses of up to a second it gives commands to the leader, stops a node, restarts
 * one, cuts the network in two or joins it, on a network that loses and holds up messages. At the end it joins the
 * network, restarts every node, and waits until a last command is applied everywhere. The nodes in [forgetful] never write
 * the entries they say are on disk, a cluster broken on purpose. Test thread only.
 */
internal class RandomRun(
    private val seed: Int,
    private val length: Duration = 20.seconds,
    private val forgetful: Set<Long> = emptySet(),
) {
    private val random = Random(seed)
    private var commands = 0

    /** Plays the run and returns what came of it. */
    fun play(): RunResult {
        val cluster = SimulatedCluster(NODES, network = RUN_NETWORK, random = random, forgetful = forgetful)
        try {
            cluster.startAll()
            while (cluster.now < length) {
                doSomething(cluster)
                val until = cluster.now + LONGEST_PAUSE * random.nextDouble()
                cluster.runUntil("a pause") { cluster.now >= until }
            }
            val final = bringTogether(cluster)
            val stuck = if (final == null) listOf("the cluster did not apply a last command everywhere after it was healed") else emptyList()
            return RunResult(cluster.leaders, final, stuck + brokenSafetyRules(cluster.leaders, cluster.appliedRuns, final))
        } finally {
            cluster.close()
        }
    }

    private fun doSomething(cluster: SimulatedCluster) {
        val running = NODES.filterNot(cluster::isStopped)
        val stopped = NODES.filter(cluster::isStopped)
        when (random.nextInt(5)) {
            0, 1 -> cluster.leaderOrNull()?.let { leader -> repeat(random.nextInt(1, 4)) { cluster.submit(leader.number, nextCommand()) } }
            2 -> if (running.size > 1) cluster.stop(running.random(random))
            3 -> if (stopped.isNotEmpty()) cluster.restart(stopped.random(random))
            else -> if (random.nextBoolean()) cluster.heal() else NODES.shuffled(random).let { cluster.partition(it.take(1), it.drop(1)) }
        }
    }

    // Heals the cluster and returns what every node applied once a last command reached all, or null if none did.
    private fun bringTogether(cluster: SimulatedCluster): List<List<Byte>>? {
        cluster.heal()
        NODES.filter(cluster::isStopped).forEach(cluster::restart)
        repeat(LAST_TRIES) {
            val last = nextCommand()
            val isApplied = try {
                cluster.runUntil("a leader", LAST_WAIT) { cluster.leaderOrNull() != null }
                cluster.submit(checkNotNull(cluster.leaderOrNull()).number, last)
                cluster.runUntil("the last command everywhere", LAST_WAIT) { NODES.all { last.toList() in cluster.appliedBy(it) } }
                true
            } catch (e: IllegalStateException) {
                false // the leader may have changed before the command was committed: try another
            }
            if (isApplied) return cluster.appliedBy(NODES.first())
        }
        return null
    }

    private fun nextCommand(): ByteArray = "c${++commands}".encodeToByteArray()
}
