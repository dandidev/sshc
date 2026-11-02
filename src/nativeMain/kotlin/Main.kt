@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

package io.github.dandidev.sshc

import kotlinx.coroutines.*
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

enum class ConnState { AUTHENTICATING, READY, CLOSED }


fun main() {
    val reactor = Reactor()
    val hub = Hub(reactor)
    val server = SshServer(reactor)

    if (!server.listen()) {
        server.shutdown()
        exitProcess(1)
    }

    runBlocking {
        val logJob = launch(newSingleThreadContext("log")) { Log.run() }
        val reactorJob = launch(newSingleThreadContext("reactor")) { reactor.run() }
        launch(newSingleThreadContext("hub")) { hub.run() }
        launch(newSingleThreadContext("accept")) { server.acceptLoop() }

        reactorJob.join()        // waits until the reactor's run() returns (graceful shutdown)
        server.shutdown()        // then the server frees its bind
        Log.write("Server stopped.")
        Log.close()
        withTimeoutOrNull(1.seconds) { logJob.join() } // flush, but a stalled stdout can't block exit
        exitProcess(0)   // force exit — the blocking accept thread can't stop itself
    }
}