@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.club.Club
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
import kotlin.time.TimeSource

private const val DEFAULT_PORT = "2222"
private const val DEFAULT_HOSTKEY = "hostkey"
private const val MAX_ARGUMENTS = 3
// Logins in progress count too: an unauthenticated client holds a socket and a slot just the same.
internal const val DEFAULT_MAX_CONNECTIONS = 256
private const val MIN_CONNECTION_LIMIT = 1
private const val EXIT_STARTUP_FAILED = 1
private const val EXIT_BAD_USAGE = 2
private const val EXIT_CRASHED = 3

private fun exitWithUsage(): Nothing {
    fputs("usage: sshc [port] [hostkey-file] [max-connections]\n", stderr)
    exitProcess(EXIT_BAD_USAGE)
}

// Ends the process once the log is written, which says why it ends.
private fun exitAfterLog(status: Int): Nothing {
    Log.stop()
    exitProcess(status)
}

// What nobody catches, on any thread, ends the process, and only this can still put why into the log.
@OptIn(ExperimentalNativeApi::class)
private fun logUnhandledExceptions() {
    setUnhandledExceptionHook { exception ->
        Log.error(ProgramLogEvent.CRASH, "unhandled exception", cause = exception)
        exitAfterLog(EXIT_CRASHED)
    }
}

fun main(args: Array<String>) {
    if (args.size > MAX_ARGUMENTS) exitWithUsage()
    val maxConnections = args.getOrNull(2)?.let { it.toIntOrNull()?.takeIf { limit -> limit >= MIN_CONNECTION_LIMIT } ?: exitWithUsage() }
        ?: DEFAULT_MAX_CONNECTIONS
    signal(SIGPIPE, SIG_IGN) // a closed stdout must lose the log only, not stop the club

    Log.start() // first, as the server logs from its start
    logUnhandledExceptions()
    val startedAt = TimeSource.Monotonic.markNow()
    val clock = { startedAt.elapsedNow() }
    ShutdownSignal.install() // before announcing it's listening: a signal may come at any moment after
    val server = SshServer.startOrNull(
        port = args.getOrElse(0) { DEFAULT_PORT },
        hostkey = args.getOrElse(1) { DEFAULT_HOSTKEY },
        maxConnections = maxConnections,
        wakeFds = listOf(ShutdownSignal.fd),
        clock = clock,
    ) ?: exitAfterLog(EXIT_STARTUP_FAILED)

    val eventLoop = EventLoop(
        server,
        // A new number for every run, so that a restart can't meet what it left in the club; alone, the machine is 0.
        Clubhouse(server, Club(), FloodGuard(clock), clock, node = 0L, run = Random.nextLong()),
        tryConsumeShutdownRequest = ShutdownSignal::tryConsumeRequest,
    )

    // Returns once the reactor does, which it does once signalled, with all connections closed.
    runBlocking { launch(newSingleThreadContext("reactor")) { eventLoop.run() } }
    server.stop() // with the logins still in progress, once the reactor no longer runs

    Log.info(ProgramLogEvent.STOP, "server stopped")
    Log.stop()
    exitProcess(0) // the log thread may still be stuck in a stalled write
}
