@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.house.Clubhouse
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.native.ShutdownSignal
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.SshServer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix.fputs
import platform.posix.signal
import platform.posix.stderr
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.setUnhandledExceptionHook
import kotlin.random.Random
import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlin.time.TimeSource

private const val EXIT_STARTUP_FAILED = 1
private const val EXIT_BAD_USAGE = 2
private const val EXIT_CRASHED = 3

/** Tells [usage] on the error output and ends the process as one that was started wrong. */
internal fun exitWithUsage(usage: String): Nothing {
    fputs("$usage\n", stderr)
    exitProcess(EXIT_BAD_USAGE)
}

/** Ends the process with [status] once the log is written, which says why it ends. */
internal fun exitAfterLog(status: Int): Nothing {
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

/**
 * Runs the server as [options] say, on the [ClubBase] that [startBase] gives, until a stop is requested, and ends the
 * process. [startBase] gets the number of this run and the monotonic clock, and returns null, having logged why, if the
 * club can't be started. This is everything the programs have in common; only the club base differs.
 */
internal fun runProgram(options: ServerOptions, startBase: (run: Long, clock: () -> Duration) -> ClubBase?): Nothing {
    signal(SIGPIPE, SIG_IGN) // a closed stdout must lose the log only, not stop the club

    Log.start() // first, as the server logs from its start
    logUnhandledExceptions()
    val startedAt = TimeSource.Monotonic.markNow()
    val clock = { startedAt.elapsedNow() }
    ShutdownSignal.install() // before announcing it's listening: a signal may come at any moment after
    // A new number for every run, so that a restart can't meet what it left in the club.
    val run = Random.nextLong()
    val base = startBase(run, clock) ?: exitAfterLog(EXIT_STARTUP_FAILED)
    val server = SshServer.startOrNull(
        port = options.port,
        hostkey = options.hostkeyFile,
        maxConnections = options.maxConnections,
        wakeFds = listOf(ShutdownSignal.fd) + base.wakeFds,
        clock = clock,
    ) ?: exitAfterLog(EXIT_STARTUP_FAILED)

    val eventLoop = EventLoop(
        server,
        Clubhouse(server, base.club, FloodGuard(clock), clock, node = base.node, run = run),
        base,
        tryConsumeShutdownRequest = ShutdownSignal::tryConsumeRequest,
    )

    // Returns once the reactor does, which it does once signalled, with all connections closed.
    val stop = runBlocking { withContext(newSingleThreadContext("reactor")) { eventLoop.run() } }
    server.stop() // with the logins still in progress, once the reactor no longer runs

    Log.info(ProgramLogEvent.STOP, "server stopped")
    Log.stop()
    exitProcess(if (stop is StopRequest.Lost) stop.exitStatus else 0) // the log thread may still be stuck in a stalled write
}
