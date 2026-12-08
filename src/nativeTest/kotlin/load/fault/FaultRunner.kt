package io.github.dandidev.sshc.load.fault

import platform.posix.SIGCONT
import platform.posix.SIGKILL
import platform.posix.SIGSTOP
import platform.posix.SIGTERM
import platform.posix.usleep
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val POLL_PAUSE = 50.milliseconds

/** The longest a node may take to listen after its start, or to end after it was asked to. */
private val NODE_WAIT = 30.seconds

/** The longest the cluster may take to agree on a leader, or a node started again to hear it. */
private val CLUSTER_WAIT = 2.minutes

/** What the SSH server of a node writes once it listens, after the link of a node in a cluster. */
private const val LISTENING = "listening on :"

/**
 * Carries out fault plans on the [nodes] of a cluster, numbered from 1 in their order, and tells [onEvent] each thing
 * it did to them and each new leader, on the [clock]. It reads the nodes' logs as it goes, to know the leader and
 * which node listens; a wait that takes too long throws [IllegalStateException]. [isStopRequested] ends any wait
 * early. Fault program's thread only.
 */
internal class FaultRunner(
    private val nodes: List<NodeProcess>,
    private val onEvent: (FaultEvent) -> Unit,
    private val isStopRequested: () -> Boolean,
    private val clock: () -> Duration = ::monotonicNow,
) {
    private val watch = LeaderWatch(nodes.size)
    private val listening = mutableSetOf<Int>()
    private val frozen = mutableSetOf<Int>()
    private val ending = mutableSetOf<Int>() // the nodes this runner asked to end, whose end is no news
    private var leader: Int? = null
    private var doneTo = mutableMapOf<Int, Int>()

    /** Whether a stop was asked for while the runner waited. */
    var isStopped = false
        private set

    /** Starts every node, one after the other, each once it listens. */
    fun startAll() = nodes.forEach(::start)

    /** Does the steps of [plan] in order; stops early if a stop is asked for. */
    fun run(plan: FaultPlan) {
        doneTo = mutableMapOf()
        for ((index, step) in plan.steps.withIndex()) {
            if (isStopped) return
            perform(step)?.let { doneTo[index] = it }
        }
    }

    /** Keeps reading the nodes' logs, and telling of new leaders, until [isDone] or a stop is asked for. */
    fun watchUntil(isDone: () -> Boolean) = waitUntil("the end", Duration.INFINITE, isDone)

    /** Asks every running node to stop, thaws a frozen one first, and waits until each has. */
    fun stopAll() {
        isStopped = false
        for (node in nodes.filter { it.isRunning }) {
            if (node.number in frozen) node.signal(SIGCONT)
            ending += node.number
            node.signal(SIGTERM)
        }
        for (node in nodes) waitForEnd(node)
    }

    private fun perform(step: FaultStep): Int? = when (step) {
        is FaultStep.Wait -> null.also { val until = clock() + step.duration; waitUntil("the wait", Duration.INFINITE) { clock() >= until } }
        is FaultStep.Kill -> nodeOf(step.node).also { node ->
            ending += node.number
            tell(FaultEventKind.KILLED, node)
            node.signal(SIGKILL)
            waitForEnd(node)
        }.number
        is FaultStep.Stop -> nodeOf(step.node).also { node ->
            ending += node.number
            // Told before the signal, as a kill is: the verdict looks for who was on the node then, and a node that
            // ends closes its connections within a millisecond.
            tell(FaultEventKind.STOPPED, node)
            node.signal(SIGTERM)
            waitForEnd(node)
        }.number
        is FaultStep.Freeze -> nodeOf(step.node).also { node -> freeze(node, step.duration) }.number
        is FaultStep.Restart -> nodeOf(step.node).also { node -> if (!node.isRunning) start(node) }.number
        FaultStep.AwaitLeader -> null.also { waitUntil("a leader", CLUSTER_WAIT) { leader != null } }
        is FaultStep.AwaitCaughtUp -> nodeOf(step.node).also { node ->
            waitUntil("node ${node.number} to hear the cluster", CLUSTER_WAIT) { watch.hearsCluster(node.number) }
        }.number
    }

    private fun start(node: NodeProcess) {
        watch.forget(node.number)
        listening -= node.number
        node.start()
        waitUntil("node ${node.number} to listen", NODE_WAIT) { node.number in listening || !node.isRunning }
        check(node.isRunning) { "node ${node.number} ended as it started; its log tells why" }
        tell(FaultEventKind.STARTED, node, node.pid)
    }

    private fun freeze(node: NodeProcess, duration: Duration) {
        node.signal(SIGSTOP)
        frozen += node.number
        tell(FaultEventKind.FROZEN, node)
        val until = clock() + duration
        waitUntil("the freeze", Duration.INFINITE) { clock() >= until }
        node.signal(SIGCONT)
        frozen -= node.number
        tell(FaultEventKind.THAWED, node)
    }

    private fun waitForEnd(node: NodeProcess) {
        if (!node.isRunning) return
        waitUntil("node ${node.number} to end", NODE_WAIT) { !node.isRunning }
    }

    // The node a step names, found now: the leader and a follower wait for the cluster to agree on a leader first.
    private fun nodeOf(ref: NodeRef): NodeProcess {
        val number = when (ref) {
            NodeRef.Leader -> awaitLeader()
            NodeRef.Follower -> awaitLeader().let { leader -> running().filter { it != leader && it !in frozen }.minOrNull() }
                ?: error("there is no running follower")
            is NodeRef.Numbered -> ref.number
            is NodeRef.DoneTo -> doneTo[ref.step] ?: error("step ${ref.step} was done to no node")
        }
        return nodes.getOrNull(number - 1) ?: error("there is no node $number")
    }

    private fun awaitLeader(): Int {
        waitUntil("a leader", CLUSTER_WAIT) { leader != null }
        return checkNotNull(leader) { "the wait for a leader was stopped" }
    }

    private fun running() = nodes.filter { it.isRunning }.map { it.number }.toSet()

    // Waits, reading the logs meanwhile, until [isDone]; throws if it takes longer than [limit].
    private fun waitUntil(what: String, limit: Duration, isDone: () -> Boolean) {
        val deadline = clock() + limit
        while (true) {
            readNodes()
            if (isDone()) return
            if (isStopRequested()) isStopped = true
            if (isStopped) return
            check(clock() < deadline) { "waited over $limit for $what" }
            usleep(POLL_PAUSE.inWholeMicroseconds.toUInt())
        }
    }

    private fun readNodes() {
        for (node in nodes) {
            for (line in node.takeNewLines()) {
                if (LISTENING in line) listening += node.number
                watch.see(node.number, line)
            }
            if (node.tryReapExited()) {
                watch.forget(node.number)
                frozen -= node.number
                if (!ending.remove(node.number)) tell(FaultEventKind.EXITED, node)
            }
        }
        val now = watch.leaderOrNull(running() - frozen)
        if (now != null && now != leader) tell(FaultEventKind.LEADER, nodes[now - 1])
        leader = now
    }

    private fun tell(kind: FaultEventKind, node: NodeProcess, pid: Int? = null) = onEvent(FaultEvent(clock(), kind, node.number, pid))
}
