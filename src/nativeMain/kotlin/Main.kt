@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

package io.github.dandidev.sshc

import kotlinx.coroutines.*

enum class ConnState { AUTHENTICATING, READY, CLOSED }


fun main() {
    val reactor = Reactor()
    val hub = Hub(reactor)
    val server = SshServer(reactor)

    runBlocking {
        launch(newSingleThreadContext("reactor")) { reactor.run() }
        launch(newSingleThreadContext("hub")) { hub.run() }
        launch(newSingleThreadContext("accept")) { server.start() }
        awaitCancellation()
    }
}