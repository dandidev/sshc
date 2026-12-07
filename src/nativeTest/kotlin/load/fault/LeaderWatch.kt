package io.github.dandidev.sshc.load.fault

import io.github.dandidev.sshc.cluster.LEADER_NOTE

/**
 * The leader of a cluster of [nodeCount] nodes as their logs tell it: each node tells the leader it learns of, and a
 * node is the leader once more than half of all the nodes name it and it runs. Fault program's thread only.
 */
internal class LeaderWatch(private val nodeCount: Int) {
    private val told = mutableMapOf<Int, Int>()

    /** Takes in [line] of the log of the node numbered [node]. */
    fun see(node: Int, line: String) {
        leaderInOrNull(line)?.let { told[node] = it }
    }

    /** Forgets what the node numbered [node] told, as it has stopped or starts again. */
    fun forget(node: Int) {
        told.remove(node)
    }

    /** Returns the leader among the [running] nodes, or null if no running node is named by more than half of all. */
    fun leaderOrNull(running: Set<Int>): Int? =
        told.filterKeys { it in running }.values.groupingBy { it }.eachCount()
            .entries.firstOrNull { (leader, count) -> leader in running && count > nodeCount / 2 }?.key

    /** Returns whether the node numbered [node] has told a leader since it was last forgotten: it hears the cluster. */
    fun hearsCluster(node: Int): Boolean = node in told

    private fun leaderInOrNull(line: String): Int? {
        val start = line.indexOf(LEADER_NOTE).takeIf { it >= 0 } ?: return null
        return line.substring(start + LEADER_NOTE.length).takeWhile { it.isDigit() }.toIntOrNull()
    }
}
