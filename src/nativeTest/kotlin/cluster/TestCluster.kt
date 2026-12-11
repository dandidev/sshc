@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.findFreePort
import io.github.dandidev.sshc.link.NodeAddress
import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.link.Received
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.raft.RaftNode
import io.github.dandidev.sshc.raft.RaftStorage
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.posix.POLLIN
import platform.posix.close
import platform.posix.mkdtemp
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.system
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val STEP = 5.milliseconds
private val KEY = ByteArray(32) { it.toByte() }

/** One node of a [TestCluster]: its club, and the log under it, which the test drives. */
internal class TestNode(val club: ReplicatedClub, private val log: ReplicatedLog) : Club by club {
    val isLeader: Boolean get() = log.isLeader
    val isCutOff: Boolean get() = log.isCutOff
    val wakeFd: Int get() = log.wakeFd

    fun advance() = log.advance()

    fun timeUntilDue(): Duration = log.timeUntilDue()

    fun propose(bytes: ByteArray) = log.propose(bytes)

    fun receive(received: Received) = log.receive(received)

    fun close() = log.close()
}

/**
 * Nodes 1 to 3 of a cluster in one process: each a [ReplicatedClub] over a real link on loopback, real files in a
 * directory of its own and a club in memory, all on one clock that only [runUntil] moves, so that seconds of elections
 * take no time. Test thread only.
 */
internal class TestCluster(
    private val maxWaitingCommands: Int = 1024,
    private val silence: Duration = DEFAULT_SILENCE,
    private val snapshotEvery: Long = RaftNode.DEFAULT_SNAPSHOT_EVERY,
    private val snapshotKeep: Long = RaftNode.DEFAULT_SNAPSHOT_KEEP,
) {
    private val directory = temporaryDirectory()
    private val ports = (1L..3L).associateWith { findFreePort() }
    private val running = linkedMapOf<Long, TestNode>()
    private val paused = mutableSetOf<Long>()
    private val runs = mutableMapOf<Long, Long>()

    /** The time now on the cluster's clock. */
    var now: Duration = Duration.ZERO
        private set

    /** What each node was told to log, by node number. */
    val notes = mutableMapOf<Long, MutableList<String>>().withDefault { mutableListOf() }

    /** Returns the club of node [id] that is running, which holds what the node has applied. */
    fun club(id: Long): TestNode = checkNotNull(running[id]) { "node $id is not running" }

    /** Returns the run of node [id] that is running, or that last ran. */
    fun run(id: Long): Long = checkNotNull(runs[id]) { "node $id never started" }

    /** Starts node [id], from what its directory holds. */
    fun start(id: Long) {
        val link = checkNotNull(
            NodeLink.startOrNull(
                self = NodeId(id),
                listenOn = address(id),
                peers = ports.keys.filter { it != id }.associate { NodeId(it) to address(it) },
                clusterKey = KEY,
                clock = { now },
                settings = io.github.dandidev.sshc.link.LinkSettings(reconnectAfter = 50.milliseconds, helloWithin = 2.seconds),
            ) { notes.getOrPut(id) { mutableListOf() } += "link: $it" },
        )
        val run = Random.nextLong()
        runs[id] = run
        val note: (String) -> Unit = { notes.getOrPut(id) { mutableListOf() } += it }
        val replica = ClubReplica(reservedFirst = '*', note = note)
        val log = ReplicatedLog(
            raft = RaftNode.create(
                NodeId(id),
                ports.keys.map(::NodeId),
                seed = id.toInt() + 100 * (++starts),
                snapshotEvery = snapshotEvery,
                snapshotKeep = snapshotKeep,
            ),
            storage = RaftStorage.open("$directory/$id") { note("slow write $it") },
            link = link,
            replica = replica,
            lostCommandOf = ::nodeLostCommandOf,
            clock = { now },
            note = note,
            silenceWatch = SilenceWatch(ports.keys.filter { it != id }.map(::NodeId), silence, clock = { now }),
            maxWaitingCommands = maxWaitingCommands,
        )
        val node = TestNode(ReplicatedClub(log, replica), log)
        running[id] = node
        node.club.start(NodeId(id), run)
    }

    /** Starts all three nodes. */
    fun startAll() = ports.keys.forEach(::start)

    /** Stops node [id] as a crash would: nothing is said, and its directory stays. */
    fun stop(id: Long) {
        running.remove(id)?.close()
    }

    /** Stops the rounds of node [id], as a cut-off or stalled node: it hears and says nothing, but keeps all it has. */
    fun pause(id: Long) {
        paused += id
    }

    /** Lets node [id] do its rounds again after [pause]. */
    fun resume(id: Long) {
        paused -= id
    }

    /** Returns the leader among the nodes that run, or null. */
    fun leaderOrNull(): Long? = running.entries.firstOrNull { it.value.isLeader }?.key

    /** Lets time go on in steps, every running node doing its round each, until [done] holds; fails after [limit] of it. */
    fun runUntil(what: String, limit: Duration = 30.seconds, done: () -> Boolean) {
        val end = now + limit
        while (!done()) {
            check(now < end) { "took over $limit: $what; notes: $notes" }
            now += STEP
            val going = running.filterKeys { it !in paused }.values
            going.forEach { it.advance() }
            waitReadable(going.map { it.wakeFd })
        }
    }

    /** Stops every node and removes the directory. */
    fun close() {
        running.values.forEach { it.close() }
        running.clear()
        system("rm -rf '$directory'")
    }

    private var starts = 0

    private fun address(id: Long) = checkNotNull(NodeAddress.ofOrNull("127.0.0.1:${checkNotNull(ports[id])}"))
}

/** Returns a new directory under /tmp, which the caller removes. */
internal fun temporaryDirectory(): String =
    memScoped { mkdtemp("/tmp/sshc-cluster-XXXXXX".cstr.ptr)?.toKString() ?: error("mkdtemp failed") }

// Waits a moment on the descriptors, so that sockets get their turn between steps of the clock.
private fun waitReadable(fds: List<Int>) = memScoped {
    val set = allocArray<pollfd>(fds.size)
    fds.forEachIndexed { i, fd ->
        set[i].fd = fd
        set[i].events = POLLIN.convert()
    }
    poll(set, fds.size.convert(), 1)
}
