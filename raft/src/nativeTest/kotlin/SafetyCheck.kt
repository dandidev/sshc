package io.github.dandidev.sshc.raft

import io.github.dandidev.sshc.node.NodeId

/**
 * Returns the rules of Raft's safety that a run broke, from what was seen of it: that a term has one leader at most
 * ([leaders], as term and node), that the nodes apply the same commands in the same order, so that of any two runs of a
 * node one begins with the other ([appliedRuns]), and that a command once applied is never lost, so that every one is
 * in [finalApplied], what every node holds at the end, if they came to hold the same. Empty if none was broken.
 */
internal fun brokenSafetyRules(
    leaders: Set<Pair<Long, NodeId>>,
    appliedRuns: List<List<List<Byte>>>,
    finalApplied: List<List<Byte>>?,
): List<String> = buildList {
    leaders.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }.forEach { (term, nodes) ->
        add("term $term had ${nodes.size} leaders: ${nodes.map { it.number }}")
    }
    val longest = appliedRuns.maxByOrNull { it.size }.orEmpty()
    appliedRuns.filterNot { run -> longest.take(run.size) == run }.forEach { run ->
        add("a node applied ${run.size} commands in another order than ${longest.size} applied elsewhere")
    }
    if (finalApplied != null) appliedRuns.flatten().toSet().filterNot { it in finalApplied }.forEach { command ->
        add("the command ${command.toByteArray().decodeToString()} was applied and then lost")
    }
}
