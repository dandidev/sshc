@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.fault.BOTS_IN_FILE
import io.github.dandidev.sshc.load.fault.FAULT_EVENTS_FILE
import io.github.dandidev.sshc.load.fault.FAULT_PLANS
import io.github.dandidev.sshc.load.fault.FaultRunner
import io.github.dandidev.sshc.load.fault.NodeProcess
import io.github.dandidev.sshc.native.ShutdownSignal
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.F_OK
import platform.posix.access
import platform.posix.exit
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.stdout
import kotlin.random.Random

private const val LINK_PORT_OFFSET = 100 // a node's link port is its SSH port and this
private const val CLUSTER_KEY_BYTES = 32

/** What the fault program prints once every node listens, before the nodes as `--nodes` of the load generator takes them. */
internal const val READY_LINE = "ready "

/** The options of the fault program, `--name value` each. */
internal object FaultOptions {
    val server = LoadOption("server", "binary", "a text", isRequired = true) { it }
    val nodes = LoadOption("nodes", "count", "a number", isRequired = true) { it.toIntOrNull()?.takeIf { n -> n >= 1 } }
    val port = LoadOption("port", "first SSH port", "a port", isRequired = true) { it.toIntOrNull()?.takeIf { n -> n in 1..65535 - LINK_PORT_OFFSET } }
    val hostKey = LoadOption("host-key", "private key file", "a text", isRequired = true) { it }
    val maxConnections = LoadOption("max-connections", "count", "a number", isRequired = true) { it.toIntOrNull() }
    val reportDir = LoadOption("report-dir", "dir", "a text", isRequired = true) { it }
    val plan = LoadOption("plan", "none", "one of ${FAULT_PLANS.keys.sorted()}") { it.takeIf(FAULT_PLANS::containsKey) }
    val snapshotEvery = LoadOption("snapshot-every", "the server's", "a number") { it.toIntOrNull() }
    val snapshotKeep = LoadOption("snapshot-keep", "the server's", "a number") { it.toIntOrNull() }
    val cpus = LoadOption("cpus", "any", "CPUs as taskset -c takes them") { it }

    /** Every option, in the order the usage shows them. */
    val all: List<LoadOption<*>> = listOf(server, nodes, port, hostKey, maxConnections, reportDir, plan, snapshotEvery, snapshotKeep, cpus)
}

/**
 * Starts the nodes of a load run and, if a plan is asked for, does its faults to them while the bots chat: it prints
 * [READY_LINE] with the nodes once each listens, waits for [BOTS_IN_FILE] in the report folder, carries out the plan,
 * writing what it did to [FAULT_EVENTS_FILE], and then keeps the nodes running until it is told to stop, when it stops
 * them. Each node's log is in the report folder, `server.log` for one node and `node<n>.log` for a cluster, with the
 * cluster's files.
 */
fun faultsMain(args: Array<String>) {
    if (args.toList() == listOf(HELP_COMMAND)) {
        println("usage: faults ${FaultOptions.all.joinToString(" ") { it.usage }}")
        return
    }
    val given = try {
        parseOptions(args.toList(), FaultOptions.all).also { given -> FaultOptions.all.forEach { it.valueOrNull(given) } }
    } catch (e: IllegalArgumentException) {
        failWith(e.message)
    }
    val count = FaultOptions.nodes.valueOf(given)
    val directory = FaultOptions.reportDir.valueOf(given)
    val plan = FaultOptions.plan.valueOrNull(given)?.let(FAULT_PLANS::getValue)
    if (plan != null && count < 3) failWith("a fault plan needs a cluster of at least three nodes")
    ShutdownSignal.install()

    if (count > 1) writeFile("$directory/cluster.key", Random.nextBytes(CLUSTER_KEY_BYTES))
    val nodes = (1..count).map { number -> nodeProcessOf(number, count, given) }
    val events = fopen("$directory/$FAULT_EVENTS_FILE", "a") ?: failWith("can't write $directory/$FAULT_EVENTS_FILE")
    val runner = FaultRunner(
        nodes,
        onEvent = { event ->
            fputs(event.toLine() + "\n", events)
            fflush(events)
        },
        isStopRequested = ShutdownSignal::tryConsumeRequest,
    )
    try {
        runner.startAll()
        val port = FaultOptions.port.valueOf(given)
        println(READY_LINE + nodes.joinToString(",") { "${port + it.number - 1}:${it.pid}" })
        fflush(stdout)
        if (plan != null) {
            runner.watchUntil { access("$directory/$BOTS_IN_FILE", F_OK) == 0 }
            runner.run(plan)
            println("faults: the plan ${plan.name} is done")
        }
        runner.watchUntil { false }
    } catch (e: IllegalStateException) {
        println("faults: ${e.message}; the nodes run on until the end")
        fflush(stdout)
        runner.watchUntil { false }
    } finally {
        runner.stopAll()
        fclose(events)
    }
}

// The node numbered [number] of [count], as the options [given] say: in a cluster with its own cluster file.
private fun nodeProcessOf(number: Int, count: Int, given: Map<String, String>): NodeProcess {
    val directory = FaultOptions.reportDir.valueOf(given)
    val port = FaultOptions.port.valueOf(given)
    val command = FaultOptions.cpus.valueOrNull(given)?.let { listOf("taskset", "-c", it) }.orEmpty() +
        listOf(FaultOptions.server.valueOf(given), "${port + number - 1}", FaultOptions.hostKey.valueOf(given), "${FaultOptions.maxConnections.valueOf(given)}")
    if (count == 1) return NodeProcess(number, command, "$directory/server.log")
    val clusterFile = "$directory/node$number.conf"
    writeFile(clusterFile, clusterFileOf(number, count, port, directory, given).encodeToByteArray())
    return NodeProcess(number, command + listOf("--cluster", clusterFile), "$directory/node$number.log")
}

/**
 * Returns the cluster file of the node numbered [number] of [count]: it listens on its own link port, its SSH port
 * from [port] and [LINK_PORT_OFFSET], knows the link ports of the others, and keeps its Raft log in [directory].
 */
internal fun clusterFileOf(number: Int, count: Int, port: Int, directory: String, given: Map<String, String>): String = buildString {
    fun linkOf(node: Int) = "127.0.0.1:${port + LINK_PORT_OFFSET + node - 1}"
    appendLine("node=$number")
    appendLine("listen=${linkOf(number)}")
    for (other in (1..count) - number) appendLine("peer.$other=${linkOf(other)}")
    appendLine("key-file=$directory/cluster.key")
    appendLine("log-dir=$directory/raft$number")
    FaultOptions.snapshotEvery.valueOrNull(given)?.let { appendLine("snapshot-every=$it") }
    FaultOptions.snapshotKeep.valueOrNull(given)?.let { appendLine("snapshot-keep=$it") }
}

private fun writeFile(path: String, bytes: ByteArray) {
    val file = fopen(path, "w") ?: failWith("can't write $path")
    bytes.forEach { platform.posix.fputc(it.toInt() and 0xff, file) }
    fclose(file)
}

private fun failWith(message: String?): Nothing {
    println("faults: $message")
    exit(2)
    error("unreachable")
}
