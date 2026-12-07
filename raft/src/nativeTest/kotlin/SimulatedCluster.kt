package io.github.dandidev.sshc.raft

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val NETWORK_DELAY = 5.milliseconds
private val DISK_DELAY = 1.milliseconds

/**
 * A cluster of nodes in one process, with a clock and a network of its own and a directory of real files for each
 * node, which does what the program does for the module: it writes what a node says before it sends, sends, applies, and calls
 * the node again at the time it asked for, and gives its state, the list of the commands applied, when a snapshot is
 * due. Time only moves when [runUntil] says so, and a node that is [stop]ped hears nothing until it is [restart]ed
 * from its disk.
 */
internal class SimulatedCluster(
    private val ids: List<Long>,
    private val heartbeat: Duration = RaftNode.DEFAULT_HEARTBEAT,
    private val snapshotEvery: Long = RaftNode.DEFAULT_SNAPSHOT_EVERY,
    private val snapshotKeep: Long = RaftNode.DEFAULT_SNAPSHOT_KEEP,
) {
    private class Member(val id: NodeId, var node: RaftNode, var storage: RaftStorage) {
        var term = 0L
        var isStopped = false
        var timeoutAt: Duration? = null
        val applied = ArrayList<List<Byte>>()
        var installs = 0
    }

    private class Happening(val at: Duration, val to: NodeId, val event: (Duration) -> RaftEvent)

    private val directory = TempDirectory()
    private val members = ids.associate { NodeId(it) to Member(NodeId(it), newNode(it, seed = it.toInt()), openStorage(it)) }
    private val happenings = ArrayList<Happening>()
    private var restarts = 0

    /** The time now on the cluster's clock. */
    var now: Duration = Duration.ZERO
        private set

    /** Starts every node on its empty disk. */
    fun startAll() {
        members.values.forEach { start(it) }
    }

    /** Returns the node that is the leader and running, or null. */
    fun leaderOrNull(): NodeId? = members.values.firstOrNull { !it.isStopped && it.node.isLeader }?.id

    /** Returns the leader that [id] knows of, or null. */
    fun leaderKnownBy(id: Long): NodeId? = member(id).node.leader

    /** Returns the term that [id] has on its disk. */
    fun termOf(id: Long): Long = member(id).term

    /** Returns when node [id] is next due, as it last said, or null if it said nothing. */
    fun timeoutAtOf(id: Long): Duration? = member(id).timeoutAt

    /** Returns the commands that [id] holds as applied, in order: those of the snapshot it took in, then those it applied. */
    fun appliedBy(id: Long): List<List<Byte>> = member(id).applied

    /** Returns how many snapshots of the leader [id] has taken in. */
    fun installsBy(id: Long): Int = member(id).installs

    /** Returns what the stopped node [id] has on its disk. */
    fun savedBy(id: Long): SavedState? {
        check(member(id).isStopped) { "node $id still runs" }
        val storage = openStorage(id)
        return storage.load().also { storage.close() }
    }

    /** Gives the command [command] to the node [id], and returns whether it took it. */
    fun submit(id: Long, command: ByteArray): Boolean {
        val update = member(id).node.step(RaftEvent.Submit(now, command))
        handle(member(id), update)
        return !update.wasSubmitRefused
    }

    /** Stops the node [id]: nothing reaches it, and it does nothing, until it is restarted. */
    fun stop(id: Long) {
        member(id).isStopped = true
        member(id).timeoutAt = null
    }

    /** Starts the node [id] again from its disk, with nothing applied yet. */
    fun restart(id: Long) {
        val member = member(id)
        member.node.close()
        member.storage.close()
        member.storage = openStorage(id)
        member.node = newNode(id, seed = id.toInt() + ++restarts)
        member.applied.clear()
        member.isStopped = false
        start(member)
    }

    /** Closes every node. */
    fun close() {
        members.values.forEach {
            it.node.close()
            it.storage.close()
        }
        directory.delete()
    }

    /** Lets time go on, an event at a time, until [done] holds; fails with [what] if that takes over [limit]. */
    fun runUntil(what: String, limit: Duration = 30.seconds, done: () -> Boolean) {
        val end = now + limit
        while (!done()) {
            val happening = happenings.minByOrNull { it.at }
            val timer = members.values.filter { !it.isStopped && it.timeoutAt != null }.minByOrNull { checkNotNull(it.timeoutAt) }
            val timerAt = timer?.timeoutAt
            check(happening != null || timerAt != null) { "nothing left to happen while waiting for: $what" }
            if (happening != null && (timerAt == null || happening.at <= timerAt)) {
                happenings.remove(happening)
                now = maxOf(now, happening.at)
                check(now <= end) { "took over $limit: $what" }
                val member = member(happening.to.number)
                if (!member.isStopped) handle(member, member.node.step(happening.event(now)))
            } else if (timer != null && timerAt != null) {
                now = maxOf(now, timerAt)
                check(now <= end) { "took over $limit: $what" }
                timer.timeoutAt = null
                handle(timer, timer.node.step(RaftEvent.TimePassed(now)))
            }
        }
    }

    private fun member(id: Long): Member = checkNotNull(members[NodeId(id)])

    private fun newNode(id: Long, seed: Int): RaftNode =
        RaftNode.create(NodeId(id), ids.map(::NodeId), seed, heartbeat, snapshotEvery, snapshotKeep)

    private fun openStorage(id: Long): RaftStorage = RaftStorage.open("${directory.path}/$id") { error("a write took $it") }

    private fun start(member: Member) {
        val saved = member.storage.load()
        saved?.let { member.term = it.term }
        saved?.snapshot?.let { member.applied += decodeState(it.state) }
        handle(member, member.node.step(RaftEvent.Start(now, saved)))
    }

    // What the program does with an update, in the order the module asks for.
    private fun handle(member: Member, update: RaftUpdate) {
        update.snapshotToPersist?.let { member.storage.writeSnapshot(it) }
        update.snapshotToInstall?.let { member.storage.writeSnapshot(it) }
        member.storage.write(update.termAndVote, update.entries)
        update.termAndVote?.let { member.term = it.term }
        update.entries?.let { toWrite ->
            val last = toWrite.firstIndex + toWrite.entries.size - 1
            happenings += Happening(now + DISK_DELAY, member.id) { RaftEvent.Persisted(it, last) }
        }
        for (message in update.messages) {
            val from = member.id
            happenings += Happening(now + NETWORK_DELAY, message.to) { RaftEvent.Received(it, from, message.bytes) }
        }
        update.committed.forEach { member.applied += it.toList() }
        update.nextTimeoutAt?.let { member.timeoutAt = it }
        update.snapshotToInstall?.let { installed ->
            member.installs++
            member.applied.clear()
            member.applied += decodeState(installed.snapshot.state)
            handle(member, member.node.step(RaftEvent.SnapshotPersisted(now)))
        }
        if (update.isSnapshotDue) handle(member, member.node.step(RaftEvent.SnapshotTaken(now, encodeState(member.applied))))
    }

    // The state of a node, its commands applied, as a count, then each as its length and bytes.
    private fun encodeState(applied: List<List<Byte>>): ByteArray =
        applied.fold(byteArrayOf(applied.size.toByte(), (applied.size shr 8).toByte())) { all, command ->
            all + byteArrayOf(command.size.toByte()) + command.toByteArray()
        }

    private fun decodeState(bytes: ByteArray): List<List<Byte>> {
        val count = (bytes[0].toInt() and 0xff) or ((bytes[1].toInt() and 0xff) shl 8)
        var position = 2
        return List(count) {
            val size = bytes[position].toInt() and 0xff
            bytes.copyOfRange(position + 1, position + 1 + size).toList().also { position += 1 + size }
        }
    }
}
