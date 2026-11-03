@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

package io.github.dandidev.sshc

import kotlinx.coroutines.*
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

fun main() {
    val server = SshServer()
    val reactor = Reactor(Hub(), Admission(), server)

    if (!server.listen()) {
        server.close()
        exitProcess(1)
    }
    ShutdownSignal.install()

    runBlocking {
        val logJob = launch(newSingleThreadContext("log")) { Log.run() }
        val reactorJob = launch(newSingleThreadContext("reactor")) { reactor.run() }

        reactorJob.join() // returns once signalled, with all sessions closed
        server.close()

        Log.write("Server stopped.")
        Log.close()
        withTimeoutOrNull(1.seconds) { logJob.join() } // flush, but a stalled stdout can't block exit
        exitProcess(0)   // the log thread may still be stuck in that stalled write
    }
}
