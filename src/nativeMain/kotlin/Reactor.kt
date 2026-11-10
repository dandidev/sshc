package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.CRLF
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.cleanNick
import io.github.dandidev.sshc.chat.isValidName
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.ssh.SshServer
import kotlin.time.Duration

// How often to check what gives no signal: dropped sockets, deadlines and output that had no room.
internal const val HOUSEKEEPING_INTERVAL_MS = 500L
private const val POLL_WITHOUT_WAITING = 0
private const val SHUTDOWN_NOTICE = "$CRLF* server shutting down$CRLF"
private const val EXIT_STATUS_REFUSED = 1

// The messages a user may send to the room: a burst, then a steady rate.
const val MESSAGE_BURST = 8
const val MESSAGES_PER_SECOND = 1.0

/**
 * The event loop, and the one thread that owns all libssh sessions and all chat state.
 *
 * Keeping everything on this thread means none of it needs locks. It only schedules: the logins, the
 * chat and the connection each do their own work in the [server], the [chat] and [Connection]. A client
 * whose login is done enters the chat here, if the chat accepts its name.
 */
internal class Reactor(
    private val chat: Chat,
    private val server: SshServer,
    private val logQueue: LogQueue,
    private val clock: () -> Duration,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    private val connections = mutableListOf<Connection>()
    private val connectionsWithInput = ArrayDeque<Connection>()
    private val connectionsWithEvents = ArrayDeque<Connection>()
    private var lastHousekeeping = clock()

    /** Runs on the reactor thread until shutdown is requested. */
    fun run() {
        var hasMoreWork = false
        while (true) {
            // Sending can run the poll, so signals can have arrived since they were last served.
            val hasWork = hasMoreWork || connectionsWithInput.isNotEmpty() || connectionsWithEvents.isNotEmpty()
            server.waitForActivity(if (hasWork) POLL_WITHOUT_WAITING else untilHousekeeping())
            if (tryConsumeShutdownRequest()) break

            server.advanceLogins().forEach(::startConnection)
            hasMoreWork = server.hasMoreLoginWork
            serveInputs()                  // before events, so the others see a departure at once
            serveEvents()
            if (untilHousekeeping() == 0) doHousekeeping()
        }

        shutdown()
    }

    // The chat's rule for names, checked once there's a channel to tell the client on.
    private fun startConnection(client: SshClient) {
        if (!isValidName(client.username)) {
            dropForInvalidName(client)
            return
        }
        lateinit var connection: Connection
        val output = OutputQueue()
        val messageTokens = TokenBucket(MESSAGE_BURST, MESSAGES_PER_SECOND, clock())
        val chatSession = chat.newSession(
            client.fingerprint, cleanNick(client.username, client.fingerprint), output::enqueue,
            onEvents = { connectionsWithEvents += connection },
            tryTakeMessage = { messageTokens.tryTake(clock()) },
        )
        connection = Connection(
            client, chatSession, output, clock,
            onInput = { connectionsWithInput += connection },
        )
        connection.joinChat()
        client.joinWatcher() // only after joinChat: its reading would otherwise poll the shared context
        connections += connection
    }

    private fun dropForInvalidName(client: SshClient) {
        client.channel.sendSomeOrNull("${DropReason.INVALID_NAME.userMessage}$CRLF".encodeToByteArray())
        client.channel.sendExitStatus(EXIT_STATUS_REFUSED)
        logQueue.enqueueDrop(client.clientIp, DropReason.INVALID_NAME)
        client.close()
    }

    // Only those signalled before this started, as in serveEvents.
    private fun serveInputs() {
        repeat(connectionsWithInput.size) {
            val connection = connectionsWithInput.removeFirst()
            if (!connection.isClosed) {
                connection.processInput()
                connection.sendOutput()
                closeIfNeeded(connection)
            }
        }
    }

    // Only those signalled before this started: sending can't add to this round.
    private fun serveEvents() {
        repeat(connectionsWithEvents.size) {
            val connection = connectionsWithEvents.removeFirst()
            if (!connection.shouldClose) {
                connection.deliverEvents()
                connection.sendOutput()
            }
        }
    }

    private fun closeIfNeeded(connection: Connection) {
        connection.refresh()
        if (connection.shouldClose) {
            connection.dropReason?.let { logQueue.enqueueDrop(connection.clientIp, it) }
            connection.close()
            connections.remove(connection)
        }
    }

    private fun untilHousekeeping(): Int {
        val elapsed = (clock() - lastHousekeeping).inWholeMilliseconds
        return (HOUSEKEEPING_INTERVAL_MS - elapsed).coerceAtLeast(0).toInt()
    }

    private fun doHousekeeping() {
        lastHousekeeping = clock()
        for (connection in connections.toList()) {
            connection.sendOutput()
            closeIfNeeded(connection)
        }
    }

    private fun shutdown() {
        for (connection in connections) {
            connection.enqueueOutput(SHUTDOWN_NOTICE)
            connection.sendOutput()
            connection.close()
        }
        connections.clear()
        logQueue.enqueue("Reactor stopped.")
    }
}

