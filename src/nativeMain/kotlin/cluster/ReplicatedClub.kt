package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.decodeCommandOrNull
import io.github.dandidev.sshc.club.encodeCommand
import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.link.Received
import io.github.dandidev.sshc.raft.NodeId
import io.github.dandidev.sshc.raft.RaftEvent
import io.github.dandidev.sshc.raft.RaftNode
import io.github.dandidev.sshc.raft.RaftStorage
import io.github.dandidev.sshc.raft.RaftUpdate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// How many commands wait for a leader before the oldest is dropped; a person whose line is dropped gets the 10 s rule.
private const val MAX_WAITING_COMMANDS = 1024

// How long the leader hears nothing from a machine before it takes it for gone, and a node has no leader before it takes
// itself for cut off: twice the longest a write was measured to stall on a shared disk (4.3 s), so that a slow node is
// not taken for a dead one.
private val SILENCE_BEFORE_LOST = 10.seconds

/**
 * The club of a node in a cluster: a [Club] that gives each command to the cluster's log and applies to the [inner]
 * club only what a majority has on disk, so that every node applies the same commands in the same order and what the
 * club says is already safe. A command is written as bytes; the leader puts it in the log, a follower passes it to the
 * leader over the [link], and with no leader it waits here. The round is driven from outside: [advance] reads the link,
 * lets [raft] decide, writes to [storage] before anything is sent, sends, and applies; [timeUntilDue] says when to
 * call it next. A command in the log that can't be read is skipped and told to [note], on every node alike. The leader
 * keeps count of when it last heard from each of the [peers]: one silent for [SILENCE_BEFORE_LOST] is given to the log
 * as lost, once until it speaks again, so that its people leave everywhere, and it lets them go itself if it still
 * runs. Reactor thread only.
 */
internal class ReplicatedClub(
    private val node: Long,
    private val run: Long,
    private val peers: List<Long>,
    private val raft: RaftNode,
    private val storage: RaftStorage,
    private val link: NodeLink,
    private val inner: Club,
    private val reservedFirst: Char,
    private val clock: () -> Duration,
    private val note: (String) -> Unit,
    private val maxWaitingCommands: Int = MAX_WAITING_COMMANDS,
) : Club {
    private val waiting = ArrayDeque<ByteArray>()
    private var timeoutAt: Duration? = null

    // When this node last heard from each peer, kept while it is the leader, counted from when it became one.
    private val lastHeard = mutableMapOf<Long, Duration>()
    private val toldLost = mutableSetOf<Long>()
    private var wasLeader = false

    // When this node last knew of a leader, itself included: its start, before it has known one.
    private var hadLeaderAt = Duration.ZERO

    // The restart of this machine waits apart, so that waiting commands never push it out. Its place among the others
    // doesn't matter: it ends only earlier runs, which no command of this run is about.
    private var restart: ByteArray? = null

    /**
     * Whether this node has known of no leader for [SILENCE_BEFORE_LOST]: a follower that hears no leader stands for
     * election, and a leader that hears no majority steps down, so either way it is cut off from the majority.
     */
    val isCutOff: Boolean get() = clock() - hadLeaderAt >= SILENCE_BEFORE_LOST

    /** Whether this node is the leader now. */
    val isLeader: Boolean get() = raft.isLeader

    /** The descriptor that wakes the wait of the reactor when the link has something to do. */
    val wakeFd: Int get() = link.wakeFd

    /**
     * Starts the node from what is on its disk, which comes before any other call, and gives the log, as soon as there
     * is a leader, that the machine [node] has begun its run [run]: those who were on its earlier runs have lost their
     * connections, and leave, on every node.
     */
    fun start() {
        hadLeaderAt = clock()
        handle(raft.step(RaftEvent.Start(clock(), storage.load())))
        restart = encodeCommand(ClubCommand.NodeRestarted(node, run))
        sendRestartIfPossible()
    }

    override fun apply(command: ClubCommand) = propose(encodeCommand(command))

    override fun takeEvents(): Map<Presence, List<ClubEvent>> = inner.takeEvents()

    /** Does what is due: reads the link, serves the time Raft asked for, sends commands that waited, and sends out what was queued. */
    fun advance() {
        link.takeReceived().forEach(::receive)
        if (timeoutAt?.let { clock() >= it } == true) {
            timeoutAt = null
            handle(raft.step(RaftEvent.TimePassed(clock())))
        }
        releaseWaiting()
        if (raft.leader != null) hadLeaderAt = clock()
        giveUpSilentPeers()
        link.flush()
    }

    /** Returns how long it is until [advance] has something to do, or [Duration.INFINITE]. */
    fun timeUntilDue(): Duration {
        val cutOffAt = (hadLeaderAt + SILENCE_BEFORE_LOST).takeIf { raft.leader == null }
        val due = listOfNotNull(timeoutAt, nextSilenceAt(), cutOffAt).minOrNull()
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
    internal fun propose(bytes: ByteArray) {
        sendRestartIfPossible()
        route(bytes)
    }

    /** Takes what the node [Received.from] sent over the link. */
    internal fun receive(received: Received) {
        val (kind, bytes) = readNodeMessage(received.bytes) ?: return note("dropped a message of node ${received.from} that is of no known kind")
        lastHeard[received.from] = clock()
        toldLost.remove(received.from)
        when (kind) {
            NodeMessageKind.RAFT -> handle(raft.step(RaftEvent.Received(clock(), NodeId(received.from), bytes)))
            NodeMessageKind.COMMAND ->
                if (raft.isLeader) route(bytes) else note("dropped a command that node ${received.from} passed to this node, which is not the leader")
        }
    }

    // Returns false if the node is not the leader after all, which it finds out only by trying.
    private fun submit(bytes: ByteArray): Boolean {
        val update = raft.step(RaftEvent.Submit(clock(), bytes))
        if (!update.wasSubmitRefused) handle(update)
        return !update.wasSubmitRefused
    }

    private fun route(bytes: ByteArray) {
        val leader = raft.leader
        when {
            raft.isLeader -> if (!submit(bytes)) wait(bytes)
            leader != null -> link.queue(leader.number, nodeMessage(NodeMessageKind.COMMAND, bytes))
            else -> wait(bytes)
        }
    }

    private fun sendRestartIfPossible() {
        val bytes = restart ?: return
        val leader = raft.leader
        when {
            raft.isLeader -> if (submit(bytes)) restart = null
            leader != null -> {
                link.queue(leader.number, nodeMessage(NodeMessageKind.COMMAND, bytes))
                restart = null
            }
        }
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

    // A leader that has just become one counts every peer's silence from now, as it can't know how long they were silent
    // before; then it gives the log, once, each peer it hasn't heard from for too long.
    private fun giveUpSilentPeers() {
        val isLeader = raft.isLeader
        if (isLeader && !wasLeader) {
            peers.forEach { lastHeard[it] = clock() }
            toldLost.clear()
        }
        wasLeader = isLeader
        if (!isLeader) return
        for (peer in peers.filter { it !in toldLost && clock() - lastHeard.getValue(it) >= SILENCE_BEFORE_LOST }) {
            note("node $peer has been silent for $SILENCE_BEFORE_LOST: its people leave")
            toldLost += peer
            route(encodeCommand(ClubCommand.NodeLost(peer)))
        }
    }

    // When the leader is next due to give up a silent peer, or null if it isn't the leader or has given up all.
    private fun nextSilenceAt(): Duration? = if (!wasLeader) null else
        peers.filter { it !in toldLost }.mapNotNull { lastHeard[it] }.minOrNull()?.plus(SILENCE_BEFORE_LOST)

    // What the module says to do, in the order it asks: write, then send, then apply; written entries are on the disk
    // at once, so the module is told, and what that says is handled the same way.
    private fun handle(first: RaftUpdate) {
        var update: RaftUpdate? = first
        while (update != null) {
            storage.write(update.termAndVote, update.entries)
            val written = update.entries?.let { it.firstIndex + it.entries.size - 1 }
            for (message in update.messages) link.queue(message.to.number, nodeMessage(NodeMessageKind.RAFT, message.bytes))
            update.committed.forEach(::applyCommitted)
            update.nextTimeoutAt?.let { timeoutAt = it }
            update = written?.let { raft.step(RaftEvent.Persisted(clock(), it)) }
        }
    }

    private fun applyCommitted(bytes: ByteArray) {
        val command = decodeCommandOrNull(bytes, reservedFirst)
        if (command == null) note("skipped a command of the log that can't be read") else inner.apply(command)
    }
}
