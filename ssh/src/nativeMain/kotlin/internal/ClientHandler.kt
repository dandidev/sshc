package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshApiEvent
import kotlin.time.Duration

/**
 * The logged-in clients, the only place their connections are kept, each under its [ClientId]: it acts on them, sends
 * their output and tells what happened to them. A graceful close's grace is read from [clock]. Reactor thread only.
 */
internal class ClientHandler(private val clock: () -> Duration) {
    private val connections = linkedMapOf<ClientId, LibSshConnection>()
    private var lastClientNumber = 0L

    /** The number of clients still open. */
    val count: Int get() = connections.size

    /** Whether a client has something to report. */
    val hasEvents: Boolean get() = connections.values.any { it.hasEvents }

    /** The times the graceful closes in progress run out. */
    val deadlines: List<Duration> get() = connections.values.mapNotNull { it.graceDeadline }

    /**
     * Takes over the client of a finished [login], with what it [ready] established; the next [takeEvents] tells of
     * it, and of what it sent right after the shell request.
     */
    fun add(login: PendingLogin, ready: LoginProgress.Completed) {
        val id = ClientId(++lastClientNumber)
        val client = Client(id, login.clientAddress, ready.username, ready.fingerprint)
        val connection =
            LibSshConnection(client, login.session, ready.channel, clock, onClose = { connections.remove(id) })
        connection.startReading()
        connections[id] = connection
    }

    /** Adds [bytes] to the output of [client], if it is still open. */
    fun send(client: ClientId, bytes: ByteArray) {
        connections[client]?.queue(bytes)
    }

    /** Ends the connection of [client] the way it expects, if it is still open. */
    fun closeGracefully(client: ClientId, exitStatus: Int) {
        connections[client]?.closeGracefully(exitStatus)
    }

    /** Closes [client] at once, if it is still open. */
    fun closeNow(client: ClientId, exitStatus: Int?) {
        connections[client]?.closeNow(exitStatus)
    }

    /** Sends what each client's window takes of its waiting output. */
    fun flush() {
        for (connection in connections.values) connection.flush()
    }

    /** Takes what happened to the clients since the last call, in the order they logged in. */
    fun takeEvents(): List<SshApiEvent> = connections.values.flatMap { it.takeEvents() }
}
