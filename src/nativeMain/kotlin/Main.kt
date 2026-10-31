@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

package io.github.dandidev.sshc

import kotlinx.coroutines.*

enum class ConnState { AUTHENTICATING, READY, CLOSED }


fun main() {
    val reactor = Reactor()
    val hub = Hub(reactor)
    val server = SshServer(reactor)

    runBlocking {
        val reactorJob = launch(newSingleThreadContext("reactor")) { reactor.run() }
        launch(newSingleThreadContext("hub")) { hub.run() }
        launch(newSingleThreadContext("accept")) { server.start() }

        reactorJob.join()        // waits until the reactor's run() returns (graceful shutdown)
        server.shutdown()        // then the server frees its bind
        println("Server stopped.")
        kotlin.system.exitProcess(0)   // force exit — the blocking accept thread can't stop itself
    }
}