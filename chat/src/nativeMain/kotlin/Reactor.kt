package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.ssh.SshServer
import kotlin.time.Clock.System.now as wallClockNow
import kotlin.time.Duration

// How often to check what gives no signal: dropped sockets, deadlines and output that had no room.
internal const val HOUSEKEEPING_INTERVAL_MS = 500L
private const val POLL_WITHOUT_WAITING = 0
private const val SHUTDOWN_NOTICE = "$CRLF* server shutting down$CRLF"

// The messages a user may send to the room: a burst, then a steady rate.
const val MESSAGE_BURST = 8
const val MESSAGES_PER_SECOND = 1.0

/**
 * The event loop, and the one thread that owns all libssh sessions and all chat state.
 *
 * Keeping everything on this thread means none of it needs locks. It only schedules: the login,
 * the chat and the connection each do their own work in [Login], [Chat] and [Connection].
 */
class Reactor internal constructor(
    private val chat: Chat,
    private val admission: Admission,
    private val server: SshServer,
    private val logQueue: LogQueue,
    private val clock: () -> Duration,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    private val logins = mutableListOf<Login>()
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

            admitNewConnection()
            hasMoreWork = advanceLogins()
            serveInputs()                  // before events, so the others see a departure at once
            serveEvents()
            if (untilHousekeeping() == 0) doHousekeeping()
        }

        shutdown()
    }

    // One per round: more waiting ones keep the socket readable, so the next poll returns at once.
    private fun admitNewConnection() {
        val session = server.acceptOrNull() ?: return
        val ip = session.clientIp
        val fromIp = logins.count { it.clientIp == ip } + connections.count { it.clientIp == ip }
        val total = logins.size + connections.size
        if (!admission.tryAdmit(ip, totalConnections = total, connectionsFromIp = fromIp, now = clock())) {
            logDrop(ip, DropReason.TOO_MANY_CONNECTIONS)
            session.close()
            return
        }
        val login = Login(session, logQueue, clock)
        if (login.advance() != LoginStatus.Pending) {
            login.close()
            return
        }
        logins += login
    }

    // True if a login has more to do right away, without waiting for its socket.
    private fun advanceLogins(): Boolean {
        val pending = logins.iterator()
        while (pending.hasNext()) {
            val login = pending.next()
            when (val status = login.advance()) {
                LoginStatus.Pending -> continue
                LoginStatus.Failed -> login.close()
                is LoginStatus.Dropped -> {
                    logDrop(login.clientIp, status.reason)
                    login.close()
                }
                is LoginStatus.Ready -> connections += createConnection(login, status)
            }
            pending.remove()
        }
        return logins.any { it.hasMoreWork }
    }

    private fun logDrop(ip: String, reason: DropReason) = logQueue.enqueue("${wallClockNow()};Drop;${reason.name};$ip")

    private fun createConnection(login: Login, ready: LoginStatus.Ready): Connection {
        lateinit var connection: Connection
        val output = OutputQueue()
        val messageTokens = TokenBucket(MESSAGE_BURST, MESSAGES_PER_SECOND, clock())
        val chatSession = chat.newSession(
            ready.fingerprint, ready.nick, output::enqueue,
            onEvents = { connectionsWithEvents += connection },
            tryTakeMessage = { messageTokens.tryTake(clock()) },
        )
        connection = Connection(
            login.session, ready.channel, chatSession, output, clock,
            onInput = { connectionsWithInput += connection },
        )
        connection.joinChat()
        login.session.joinWatcher() // only after joinChat: its reading would otherwise poll the shared context
        return connection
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
            connection.dropReason?.let { logDrop(connection.clientIp, it) }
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
        logins.forEach(Login::close)
        logins.clear()
        for (connection in connections) {
            connection.enqueueOutput(SHUTDOWN_NOTICE)
            connection.sendOutput()
            connection.close()
        }
        connections.clear()
        logQueue.enqueue("Reactor stopped.")
    }
}

/**
 * The chat server's event loop on [server], with a room of its own and at most [maxConnections] clients at
 * a time. It logs to [logQueue], reads the time from [clock], and stops once [tryConsumeShutdownRequest] says
 * so. It's the one way to build a [Reactor] from outside the module, so the room and its rules stay inside.
 */
fun chatReactor(
    server: SshServer,
    logQueue: LogQueue,
    maxConnections: Int,
    clock: () -> Duration,
    tryConsumeShutdownRequest: () -> Boolean,
): Reactor = Reactor(Chat(), Admission(maxConnections), server, logQueue, clock, tryConsumeShutdownRequest)
