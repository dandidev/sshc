package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshApiEvent
import io.github.dandidev.sshc.ssh.internal.LibSshServer
import kotlin.time.Duration

/**
 * A server without libssh, to stand behind `SshApi`: it makes the clients and passes what is done to one on to its [FakeClient]: a test lines
 * up what happens in each round as events, and reads how long the reactor was let wait. Once the rounds run out, the
 * reactor is told to shut down.
 */
internal class FakeSshServer : LibSshServer() {
    /** What happens while the reactor waits, one per round, oldest first; each adds to [events]. */
    val rounds = ArrayDeque<() -> Unit>()

    /** The events the current round reports, in order. */
    val events = mutableListOf<SshApiEvent>()

    /** The timeout of every wait, in order. */
    val timeouts = mutableListOf<Duration>()

    private val clients = mutableMapOf<ClientId, FakeClient>()
    private var isShutdownRequested = false

    /** Returns a new client of this server, known to it by its own id. */
    fun client(
        name: String = "alice",
        clientAddress: String = "203.0.113.7:50001",
        keyFingerprint: String = "SHA256:$name",
    ): FakeClient =
        FakeClient(ClientId(clients.size + 1L), name, clientAddress, keyFingerprint).also { clients[it.id] = it }

    /** What the reactor gets as its shutdown request. */
    fun tryConsumeShutdownRequest(): Boolean = isShutdownRequested.also { isShutdownRequested = false }

    override fun start(
        port: String,
        hostkey: String,
        maxConnections: Int,
        wakeFd: Int,
        clock: () -> Duration,
    ): Boolean = true

    override fun awaitEvents(timeout: Duration): List<SshApiEvent> {
        timeouts += timeout
        val round = rounds.removeFirstOrNull()
        if (round == null) isShutdownRequested = true else round()
        return events.toList().also { events.clear() }
    }

    override fun send(client: ClientId, bytes: ByteArray) {
        clients[client]?.queue(bytes)
    }

    override fun closeGracefully(client: ClientId, exitStatus: Int) {
        clients[client]?.closeGracefully(exitStatus)
    }

    override fun closeNow(client: ClientId, exitStatus: Int?) {
        clients[client]?.closeNow(exitStatus)
    }

    override fun stop() {}
}
