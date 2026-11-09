@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.DEFAULT_MAX_CONNECTIONS
import io.github.dandidev.sshc.chat.LogQueue
import io.github.dandidev.sshc.chat.chatReactor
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
private const val MAX_ARGUMENTS = 3
private const val MIN_CONNECTION_LIMIT = 1
private const val EXIT_STARTUP_FAILED = 1
private const val EXIT_BAD_USAGE = 2
private val LOG_FLUSH_TIMEOUT = 1.seconds

private fun exitWithUsage(): Nothing {
    fputs("usage: sshc [port] [hostkey-file] [max-connections]\n", stderr)
    exitProcess(EXIT_BAD_USAGE)
}

fun main(args: Array<String>) {
    if (args.size > MAX_ARGUMENTS) exitWithUsage()
    val maxConnections = args.getOrNull(2)?.let { it.toIntOrNull()?.takeIf { limit -> limit >= MIN_CONNECTION_LIMIT } ?: exitWithUsage() }
        ?: DEFAULT_MAX_CONNECTIONS
    signal(SIGPIPE, SIG_IGN) // a closed stdout must lose the log only, not stop the chat

    val logQueue = LogQueue()
    ShutdownSignal.install() // before announcing it's listening: a signal may come at any moment after
    val server = openSshServer(
        port = args.getOrElse(0) { DEFAULT_PORT },
        hostkey = args.getOrElse(1) { DEFAULT_HOSTKEY },
        onError = logQueue::enqueue,
    ) ?: exitProcess(EXIT_STARTUP_FAILED)
    server.wakeWhenReadable(ShutdownSignal.fd)

    val startedAt = TimeSource.Monotonic.markNow()
    val reactor = chatReactor(
        server, logQueue, maxConnections,
        clock = { startedAt.elapsedNow() },
        tryConsumeShutdownRequest = ShutdownSignal::tryConsumeRequest,
    )

    runBlocking {
        val logJob = launch(newSingleThreadContext("log")) { logQueue.drain() }
        val reactorJob = launch(newSingleThreadContext("reactor")) { reactor.run() }

        reactorJob.join() // returns once signalled, with all sessions closed
        server.close()

        logQueue.enqueue("Server stopped.")
        logQueue.close()
        withTimeoutOrNull(LOG_FLUSH_TIMEOUT) { logJob.join() } // flush, but a stalled stdout can't block exit
        exitProcess(0)   // the log thread may still be stuck in that stalled write
    }
}
