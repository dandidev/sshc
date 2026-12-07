@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.cluster.Alone
import io.github.dandidev.sshc.cluster.Cluster
import io.github.dandidev.sshc.cluster.ClusterConfig
import io.github.dandidev.sshc.cluster.ClusterNode
import io.github.dandidev.sshc.cluster.readFileOrNull
import io.github.dandidev.sshc.house.Clubhouse
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.native.ShutdownSignal
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.SshServer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.*
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix.fputs
import platform.posix.signal
import platform.posix.stderr
import kotlin.random.Random
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.setUnhandledExceptionHook
import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlin.time.TimeSource

private const val DEFAULT_PORT = "2222"
private const val DEFAULT_HOSTKEY = "hostkey"
private const val MAX_ARGUMENTS = 3
private const val CLUSTER_OPTION = "--cluster"
// Logins in progress count too: an unauthenticated client holds a socket and a slot just the same.
internal const val DEFAULT_MAX_CONNECTIONS = 256
private const val MIN_CONNECTION_LIMIT = 1
private const val EXIT_STARTUP_FAILED = 1
private const val EXIT_BAD_USAGE = 2
private const val EXIT_CRASHED = 3
private const val EXIT_CUT_OFF = 4

private fun exitWithUsage(): Nothing {
    fputs("usage: sshc [port] [hostkey-file] [max-connections] [$CLUSTER_OPTION cluster-file]\n", stderr)
    exitProcess(EXIT_BAD_USAGE)
}

// Ends the process once the log is written, which says why it ends.
private fun exitAfterLog(status: Int): Nothing {
    Log.stop()
    exitProcess(status)
}

// Starts this program as a node of the cluster that the file says, or returns null, with the reason in the log.
private fun startClusterNodeOrNull(file: String, run: Long, clock: () -> Duration): Cluster? {
    val note = { message: String -> Log.info(ProgramLogEvent.CLUSTER, message) }
    val text = readFileOrNull(file)?.decodeToString() ?: return null.also { note("cluster file: $file can't be read") }
    val config = ClusterConfig.parseOrNull(text, readFile = ::readFileOrNull, note = note) ?: return null
    val node = ClusterNode.startOrNull(config, run, clock, note) ?: return null
    note("node ${config.node} of a cluster with ${config.peers.size} others, listening on ${config.listenOn.host}:${config.listenOn.port}")
    return node
}

// What nobody catches, on any thread, ends the process, and only this can still put why into the log.
@OptIn(ExperimentalNativeApi::class)
private fun logUnhandledExceptions() {
    setUnhandledExceptionHook { exception ->
        Log.error(ProgramLogEvent.CRASH, "unhandled exception", cause = exception)
        exitAfterLog(EXIT_CRASHED)
    }
}

// The cluster file named after the last argument `--cluster`, or null if there is none; other arguments are left to the caller.
private fun clusterFileOrNull(args: Array<String>): String? =
    if (args.size >= 2 && args[args.size - 2] == CLUSTER_OPTION) args.last() else null

fun main(allArguments: Array<String>) {
    val clusterFile = clusterFileOrNull(allArguments)
    val args = if (clusterFile == null) allArguments else allArguments.copyOfRange(0, allArguments.size - 2)
    if (args.size > MAX_ARGUMENTS) exitWithUsage()
    val maxConnections = args.getOrNull(2)?.let { it.toIntOrNull()?.takeIf { limit -> limit >= MIN_CONNECTION_LIMIT } ?: exitWithUsage() }
        ?: DEFAULT_MAX_CONNECTIONS
    signal(SIGPIPE, SIG_IGN) // a closed stdout must lose the log only, not stop the club

    Log.start() // first, as the server logs from its start
    logUnhandledExceptions()
    val startedAt = TimeSource.Monotonic.markNow()
    val clock = { startedAt.elapsedNow() }
    ShutdownSignal.install() // before announcing it's listening: a signal may come at any moment after
    // A new number for every run, so that a restart can't meet what it left in the club.
    val run = Random.nextLong()
    val cluster = if (clusterFile == null) Alone() else startClusterNodeOrNull(clusterFile, run, clock) ?: exitAfterLog(EXIT_STARTUP_FAILED)
    val server = SshServer.startOrNull(
        port = args.getOrElse(0) { DEFAULT_PORT },
        hostkey = args.getOrElse(1) { DEFAULT_HOSTKEY },
        maxConnections = maxConnections,
        wakeFds = listOf(ShutdownSignal.fd) + cluster.wakeFds,
        clock = clock,
    ) ?: exitAfterLog(EXIT_STARTUP_FAILED)

    val eventLoop = EventLoop(
        server,
        Clubhouse(server, cluster.club, FloodGuard(clock), clock, node = cluster.node, run = run),
        cluster,
        tryConsumeShutdownRequest = ShutdownSignal::tryConsumeRequest,
    )

    // Returns once the reactor does, which it does once signalled, with all connections closed.
    val end = runBlocking { withContext(newSingleThreadContext("reactor")) { eventLoop.run() } }
    server.stop() // with the logins still in progress, once the reactor no longer runs

    Log.info(ProgramLogEvent.STOP, "server stopped")
    Log.stop()
    // Non-zero when cut off, so that what runs the program starts it again and sees it as a failure.
    exitProcess(if (end == LoopEnd.CUT_OFF) EXIT_CUT_OFF else 0) // the log thread may still be stuck in a stalled write
}
