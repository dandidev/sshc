@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.*
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix.fputs
import platform.posix.signal
import platform.posix.stderr
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

private const val DEFAULT_PORT = "2222"
private const val DEFAULT_HOSTKEY = "hostkey"

fun main(args: Array<String>) {
    if (args.size > 2) {
        fputs("usage: sshc [port] [hostkey-file]\n", stderr)
        exitProcess(2)
    }
    signal(SIGPIPE, SIG_IGN) // a closed stdout must lose the log only, not stop the chat

    val log = Log()
    val server = SshServer(args.getOrElse(0) { DEFAULT_PORT }, args.getOrElse(1) { DEFAULT_HOSTKEY }, log)
    val reactor = Reactor(Hub(), Admission(), server, log)

    if (!server.listen()) {
        server.close()
        exitProcess(1)
    }
    ShutdownSignal.install()

    runBlocking {
        val logJob = launch(newSingleThreadContext("log")) { log.run() }
        val reactorJob = launch(newSingleThreadContext("reactor")) { reactor.run() }

        reactorJob.join() // returns once signalled, with all sessions closed
        server.close()

        log.write("Server stopped.")
        log.close()
        withTimeoutOrNull(1.seconds) { logJob.join() } // flush, but a stalled stdout can't block exit
        exitProcess(0)   // the log thread may still be stuck in that stalled write
    }
}
