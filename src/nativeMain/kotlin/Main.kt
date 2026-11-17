@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.native.ShutdownSignal
import io.github.dandidev.sshc.ssh.openSshServer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.*
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix.fputs
import platform.posix.signal
import platform.posix.stderr
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val DEFAULT_PORT = "2222"
private const val DEFAULT_HOSTKEY = "hostkey"
private const val MAX_ARGUMENTS = 4
// Logins in progress count too: an unauthenticated client holds a socket and a slot just the same.
internal const val DEFAULT_MAX_CONNECTIONS = 256
private const val MIN_CONNECTION_LIMIT = 1
private const val EXIT_STARTUP_FAILED = 1
private const val EXIT_BAD_USAGE = 2
private val LOG_FLUSH_TIMEOUT = 1.seconds

// How long a person whose connection was lost stays in the chat for a new login, before they leave.
private val DEFAULT_LOST_GRACE = 30.seconds

// How the event loop is timed. Changed here and rebuilt, not by an argument; see docs/load-run.md for comparing the two.
private val REACTOR_MODE = ReactorMode.SCHEDULED

private fun exitWithUsage(): Nothing {
    fputs("usage: sshc [port] [hostkey-file] [max-connections] [grace-seconds]\n", stderr)
    exitProcess(EXIT_BAD_USAGE)
}

fun main(args: Array<String>) {
    if (args.size > MAX_ARGUMENTS) exitWithUsage()
    val maxConnections = args.getOrNull(2)?.let { it.toIntOrNull()?.takeIf { limit -> limit >= MIN_CONNECTION_LIMIT } ?: exitWithUsage() }
        ?: DEFAULT_MAX_CONNECTIONS
    val lostGrace = args.getOrNull(3)?.let { it.toIntOrNull()?.takeIf { seconds -> seconds >= 0 }?.seconds ?: exitWithUsage() }
        ?: DEFAULT_LOST_GRACE
    signal(SIGPIPE, SIG_IGN) // a closed stdout must lose the log only, not stop the chat

    val logQueue = LogQueue()
    val startedAt = TimeSource.Monotonic.markNow()
    val clock = { startedAt.elapsedNow() }
    ShutdownSignal.install() // before announcing it's listening: a signal may come at any moment after
    val timing = timingFor(REACTOR_MODE, clock)
    val server = openSshServer(
        port = args.getOrElse(0) { DEFAULT_PORT },
        hostkey = args.getOrElse(1) { DEFAULT_HOSTKEY },
        maxConnections = maxConnections,
        clock = clock,
        events = ServerEvents(logQueue),
        wakeAt = timing::wakeAt,
    ) ?: exitProcess(EXIT_STARTUP_FAILED)
    server.wakeWhenReadable(ShutdownSignal.fd)

    val eventLoop = EventLoop(
        server, logQueue, clock, lostGrace = lostGrace, timing = timing,
        tryConsumeShutdownRequest = ShutdownSignal::tryConsumeRequest,
    )

    runBlocking {
        val logJob = launch(newSingleThreadContext("log")) { logQueue.drain() }
        val reactorJob = launch(newSingleThreadContext("reactor")) { eventLoop.run() }

        reactorJob.join() // returns once signalled, with all connections closed
        server.close() // with the logins still in progress, once the reactor no longer runs

        logQueue.enqueue("Server stopped.")
        logQueue.close()
        withTimeoutOrNull(LOG_FLUSH_TIMEOUT) { logJob.join() } // flush, but a stalled stdout can't block exit
        exitProcess(0)   // the log thread may still be stuck in that stalled write
    }
}
