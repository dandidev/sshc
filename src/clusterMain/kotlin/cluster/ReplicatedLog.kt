package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.link.Received
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.raft.RaftEvent
import io.github.dandidev.sshc.raft.RaftNode
import io.github.dandidev.sshc.raft.RaftStorage
import io.github.dandidev.sshc.raft.RaftUpdate
import kotlin.time.Duration

// How many commands wait for a leader before the oldest is dropped; a person whose line is dropped gets the 10 s rule.
private const val MAX_WAITING_COMMANDS = 1024

/**
 * The cluster's log as one node takes part in it: it puts the bytes of commands in one order on a majority, and gives
 * them to the [replica] in that order, so that what it applies is already safe; what they mean it doesn't know. The
 * leader puts a command in the log, a follower passes it to the leader over the [link], and with no leader it waits
 * here. The round is driven from outside: [advance] reads the link, lets [raft] decide, writes to [storage] before
 * anything is sent, sends, and applies; [timeUntilDue] says when to call it next. A peer the [silenceWatch] gives up
 * is given to the log as lost, with the command [lostCommandOf] makes of it. When Raft asks, the replica is taken as a
 * snapshot; and a snapshot, from the disk or from the leader, takes the place of what the replica held. Reactor
 * thread only.
 */
internal class ReplicatedLog(
    private val raft: RaftNode,
    private val storage: RaftStorage,
    private val link: NodeLink,
    private val replica: ClubReplica,
    private val lostCommandOf: (NodeId) -> ByteArray,
    private val clock: () -> Duration,
    private val note: (String) -> Unit,
    private val silenceWatch: SilenceWatch,
    private val maxWaitingCommands: Int = MAX_WAITING_COMMANDS,
) {
    private val waiting = ArrayDeque<ByteArray>()
    private var timeoutAt: Duration? = null

    // The restart of this machine waits apart, so that waiting commands never push it out. Its place among the others
    // doesn't matter: it ends only earlier runs, which no command of this run is about.
    private var restart: ByteArray? = null
    private var toldLeader: NodeId? = null

    /**
     * Whether this node is cut off from the majority, as the [silenceWatch] says: a follower that hears no leader stands
     * for election, and a leader that hears no majority steps down, so either way it knows of no leader.
     */
    val isCutOff: Boolean get() = silenceWatch.isCutOff

    /** Whether this node is the leader now. */
    val isLeader: Boolean get() = raft.isLeader

    /** The descriptor that wakes the wait of the reactor when the link has something to do. */
    val wakeFd: Int get() = link.wakeFd

    /**
     * Starts the node from what is on its disk, which comes before any other call, and gives the log, as soon as there
     * is a leader, the command [restart], which tells that this machine has begun a new run.
     */
    fun start(restart: ByteArray) {
        val saved = storage.load()
        saved?.snapshot?.let { replica.restore(it.state) }
        handle(raft.step(RaftEvent.Start(clock(), saved)))
        this.restart = restart
        sendRestartIfPossible()
    }

    /** Does what is due: reads the link, serves the time Raft asked for, sends commands that waited, and sends out what was queued. */
    fun advance() {
        link.takeReceived().forEach(::receive)
        if (timeoutAt?.let { clock() >= it } == true) {
            timeoutAt = null
            handle(raft.step(RaftEvent.TimePassed(clock())))
        }
        releaseWaiting()
        tellLeaderIfNew()
        silenceWatch.noteLeadership(raft.isLeader, hasLeader = raft.leader != null)
        for (peer in silenceWatch.takeLost()) {
            note("node $peer has been silent too long: its people leave")
            route(lostCommandOf(peer))
        }
        link.flush()
    }

    /** Returns how long it is until [advance] has something to do, or [Duration.INFINITE]. */
    fun timeUntilDue(): Duration {
        val due = listOfNotNull(timeoutAt, silenceWatch.dueAt()).minOrNull()
        val own = due?.let { (it - clock()).coerceAtLeast(Duration.ZERO) } ?: Duration.INFINITE
        return minOf(own, link.timeUntilDue())
    }

    /** Frees the node, its disk and its link. */
    fun close() {
        raft.close()
        storage.close()
        link.close()
    }

    /** Gives [bytes], the bytes of a command, to the log: the leader puts them in it, a follower passes them on, and with no leader they wait. */
    fun propose(bytes: ByteArray) {
        sendRestartIfPossible()
        route(bytes)
    }

    /** Takes what the node [Received.from] sent over the link. */
    fun receive(received: Received) {
        val (kind, bytes) = readNodeMessage(received.bytes) ?: return note("dropped a message of node ${received.from} that is of no known kind")
        silenceWatch.heard(received.from)
        when (kind) {
            NodeMessageKind.RAFT -> handle(raft.step(RaftEvent.Received(clock(), received.from, bytes)))
            NodeMessageKind.COMMAND ->
                if (raft.isLeader) route(bytes) else note("dropped a command that node ${received.from} passed to this node, which is not the leader")
        }
    }

    private fun tellLeaderIfNew() {
        val leader = raft.leader ?: return
        if (leader == toldLeader) return
        toldLeader = leader
        note(leaderNoteOf(leader))
    }

    // Returns false if the node is not the leader after all, which it finds out only by trying.
    private fun submit(bytes: ByteArray): Boolean {
        val update = raft.step(RaftEvent.Submit(clock(), bytes))
        if (!update.wasSubmitRefused) handle(update)
        return !update.wasSubmitRefused
    }

    private fun route(bytes: ByteArray) {
        if (!trySend(bytes)) wait(bytes)
    }

    // Gives the command to the leader, this node or another; false if there is none that takes it now.
    private fun trySend(bytes: ByteArray): Boolean {
        val leader = raft.leader
        return when {
            raft.isLeader -> submit(bytes)
            leader != null -> {
                link.queue(leader, nodeMessage(NodeMessageKind.COMMAND, bytes))
                true
            }
            else -> false
        }
    }

    private fun sendRestartIfPossible() {
        val bytes = restart ?: return
        if (trySend(bytes)) restart = null
    }

    private fun wait(bytes: ByteArray) {
        waiting.addLast(bytes)
        if (waiting.size > maxWaitingCommands) {
            waiting.removeFirst()
            note("a command that waited for a leader too long is dropped")
        }
    }

    private fun releaseWaiting() {
        sendRestartIfPossible()
        if (raft.leader == null) return
        val commands = waiting.toList()
        waiting.clear()
        commands.forEach(::route)
    }

    // What the module says to do, in the order it asks: write (a snapshot first), then send, then apply. Then each thing
    // the module is to be told comes in turn, and what it says to that is handled the same way: that the written entries
    // are on the disk, that the leader's snapshot is and has taken the club's place, and the club's state if it is due.
    private fun handle(update: RaftUpdate) {
        update.snapshotToPersist?.let(storage::writeSnapshot)
        update.snapshotToInstall?.let(storage::writeSnapshot)
        storage.write(update.termAndVote, update.entries)
        for (message in update.messages) link.queue(message.to, nodeMessage(NodeMessageKind.RAFT, message.bytes))
        update.committed.forEach(replica::apply)
        update.nextTimeoutAt?.let { timeoutAt = it }
        update.entries?.let { handle(raft.step(RaftEvent.Persisted(clock(), it.firstIndex + it.entries.size - 1))) }
        update.snapshotToInstall?.let { installed ->
            note("took the snapshot of the leader, at entry ${installed.snapshot.index}, in place of the club")
            replica.restore(installed.snapshot.state)
            handle(raft.step(RaftEvent.SnapshotPersisted(clock())))
        }
        if (update.isSnapshotDue) handle(raft.step(RaftEvent.SnapshotTaken(clock(), replica.snapshot())))
    }
}

/** The start of what a node tells when it learns of a leader, before the leader's number: the load run's faults read it. */
internal const val LEADER_NOTE = "the leader is node "

/** Returns what a node tells when it learns that [node] is the leader. */
internal fun leaderNoteOf(node: NodeId): String = "$LEADER_NOTE$node"
