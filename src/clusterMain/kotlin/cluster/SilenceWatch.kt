package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.node.NodeId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How long the leader hears nothing from a machine before it takes it for gone, and a node has no leader before it takes
 * itself for cut off, unless told otherwise: twice the longest a write was measured to stall on a shared disk (4.3 s),
 * so that a slow node is not taken for a dead one.
 */
internal val DEFAULT_SILENCE = 10.seconds

/**
 * The watch over silence in a cluster, on the [clock]: as the leader, when it last heard from each of the [peers], and
 * which of them it has given up for silent for [silence]; and when this node last knew of a leader, so that it can
 * tell it is cut off. It decides only; the club tells the log. Reactor thread only.
 */
internal class SilenceWatch(
    private val peers: List<NodeId>,
    private val silence: Duration,
    private val clock: () -> Duration,
) {
    // When each peer was last heard from, counted from this node's election while it is the leader.
    private val lastHeard = mutableMapOf<NodeId, Duration>()
    private val givenUp = mutableSetOf<NodeId>()
    private var isLeader = false
    private var hasLeader = false

    // When this node last knew of a leader, itself included: when the watch was made, before it has known one.
    private var hadLeaderAt = clock()

    /** Whether this node has known of no leader for [silence], and so is cut off from the majority. */
    val isCutOff: Boolean get() = clock() - hadLeaderAt >= silence

    /** Notes that [node] was heard from now; one that was given up may be given up again once it is silent again. */
    fun heard(node: NodeId) {
        lastHeard[node] = clock()
        givenUp -= node
    }

    /**
     * Notes, in each round, whether this node [isLeader] now and whether it [hasLeader], itself or another; a node that
     * has just become the leader counts every peer's silence from now, as it can't know how long they were silent.
     */
    fun noteLeadership(isLeader: Boolean, hasLeader: Boolean) {
        if (isLeader && !this.isLeader) {
            peers.forEach { lastHeard[it] = clock() }
            givenUp.clear()
        }
        this.isLeader = isLeader
        this.hasLeader = hasLeader
        if (hasLeader) hadLeaderAt = clock()
    }

    /** Returns the peers the leader is to give up now, each once until it is heard from again; none if it isn't the leader. */
    fun takeLost(): List<NodeId> {
        if (!isLeader) return emptyList()
        val lost = peers.filter { it !in givenUp && clock() - lastHeard.getValue(it) >= silence }
        givenUp += lost
        return lost
    }

    /** Returns when something is next due, a peer to give up or this node to be cut off, or null if nothing is. */
    fun dueAt(): Duration? {
        val nextLost = if (isLeader) peers.filter { it !in givenUp }.mapNotNull { lastHeard[it] }.minOrNull()?.plus(silence) else null
        val cutOffAt = if (hasLeader) null else hadLeaderAt + silence
        return listOfNotNull(nextLost, cutOffAt).minOrNull()
    }
}
