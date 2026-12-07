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

// How many commands wait for a leader before the oldest is dropped; a person whose line is dropped gets the 10 s rule.
private const val MAX_WAITING_COMMANDS = 1024

/**
 * The club of a node in a cluster: a [Club] that gives each command to the cluster's log and applies to the club
 * inside, in memory, only what a majority has on disk, so that every node applies the same commands in the same order and what the
 * club says is already safe. A command is written as bytes; the leader puts it in the log, a follower passes it to the
 * leader over the [link], and with no leader it waits here. The round is driven from outside: [advance] reads the link,
 * lets [raft] decide, writes to [storage] before anything is sent, sends, and applies; [timeUntilDue] says when to
 * call it next. A command in the log that can't be read is skipped and told to [note], on every node alike. A peer the
 * [silenceWatch] gives up is given to the log as lost, so that its people leave everywhere, and it lets them go itself
 * if it still runs. When Raft asks, the club inside is given to it as a snapshot; and a snapshot, from the disk or from
 * the leader, takes the place of the club inside. Reactor thread only.
 */
internal class ReplicatedClub(
    private val node: Long,
    private val run: Long,
    private val raft: RaftNode,
    private val storage: RaftStorage,
    private val link: NodeLink,
    private val reservedFirst: Char,
    private val clock: () -> Duration,
    private val note: (String) -> Unit,
    private val silenceWatch: SilenceWatch,
    private val maxWaitingCommands: Int = MAX_WAITING_COMMANDS,
) : Club {
    private var inner = Club()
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
     * is a leader, that the machine [node] has begun its run [run]: those who were on its earlier runs have lost their
     * connections, and leave, on every node.
     */
    fun start() {
        val saved = storage.load()
        saved?.snapshot?.let { inner = clubOf(it.state) }
        handle(raft.step(RaftEvent.Start(clock(), saved)))
        restart = encodeCommand(ClubCommand.NodeRestarted(node, run))
        sendRestartIfPossible()
    }

    override fun apply(command: ClubCommand) = propose(encodeCommand(command))

    override fun takeEvents(): Map<Presence, List<ClubEvent>> = inner.takeEvents()

    override fun snapshot(): ByteArray = inner.snapshot()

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
            route(encodeCommand(ClubCommand.NodeLost(peer)))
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
    internal fun propose(bytes: ByteArray) {
        sendRestartIfPossible()
        route(bytes)
    }

    /** Takes what the node [Received.from] sent over the link. */
    internal fun receive(received: Received) {
        val (kind, bytes) = readNodeMessage(received.bytes) ?: return note("dropped a message of node ${received.from} that is of no known kind")
        silenceWatch.heard(received.from)
        when (kind) {
            NodeMessageKind.RAFT -> handle(raft.step(RaftEvent.Received(clock(), NodeId(received.from), bytes)))
            NodeMessageKind.COMMAND ->
                if (raft.isLeader) route(bytes) else note("dropped a command that node ${received.from} passed to this node, which is not the leader")
        }
    }

    // Returns false if the node is not the leader after all, which it finds out only by trying.
    private fun tellLeaderIfNew() {
        val leader = raft.leader ?: return
        if (leader == toldLeader) return
        toldLeader = leader
        note(leaderNoteOf(leader.number))
    }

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

    // What the module says to do, in the order it asks: write (a snapshot first), then send, then apply. Then each thing
    // the module is to be told comes in turn, and what it says to that is handled the same way: that the written entries
    // are on the disk, that the leader's snapshot is and has taken the club's place, and the club's state if it is due.
    private fun handle(update: RaftUpdate) {
        update.snapshotToPersist?.let(storage::writeSnapshot)
        update.snapshotToInstall?.let(storage::writeSnapshot)
        storage.write(update.termAndVote, update.entries)
        for (message in update.messages) link.queue(message.to.number, nodeMessage(NodeMessageKind.RAFT, message.bytes))
        update.committed.forEach(::applyCommitted)
        update.nextTimeoutAt?.let { timeoutAt = it }
        update.entries?.let { handle(raft.step(RaftEvent.Persisted(clock(), it.firstIndex + it.entries.size - 1))) }
        update.snapshotToInstall?.let { installed ->
            note("took the snapshot of the leader, at entry ${installed.snapshot.index}, in place of the club")
            inner = clubOf(installed.snapshot.state)
            handle(raft.step(RaftEvent.SnapshotPersisted(clock())))
        }
        if (update.isSnapshotDue) handle(raft.step(RaftEvent.SnapshotTaken(clock(), inner.snapshot())))
    }

    // A snapshot that can't be read is a fault of this program, as only it writes them: it can't go on without the club.
    private fun clubOf(state: ByteArray): Club = checkNotNull(Club.restoredOrNull(state, reservedFirst)) { "a snapshot of the club can't be read" }

    private fun applyCommitted(bytes: ByteArray) {
        val command = decodeCommandOrNull(bytes, reservedFirst)
        if (command == null) note("skipped a command of the log that can't be read") else inner.apply(command)
    }
}

/** The start of what a node tells when it learns of a leader, before the leader's number: the load run's faults read it. */
internal const val LEADER_NOTE = "the leader is node "

/** Returns what a node tells when it learns that [node] is the leader. */
internal fun leaderNoteOf(node: Long): String = "$LEADER_NOTE$node"
