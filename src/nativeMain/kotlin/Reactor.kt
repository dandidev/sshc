package io.github.dandidev.sshc

import io.github.dandidev.sshc.native.Poller
import io.github.dandidev.sshc.native.ShutdownSignal
import io.github.dandidev.sshc.native.SshListener
import kotlin.time.Clock.System.now as wallClockNow
import kotlin.time.Duration

// How often to check what gives no signal: dropped sockets, deadlines and output that had no room.
private const val HOUSEKEEPING_INTERVAL_MS = 500L
private const val POLL_WITHOUT_WAITING = 0
private const val SHUTDOWN_NOTICE = "$CRLF* server shutting down$CRLF"

/**
 * The event loop, and the one thread that owns all libssh sessions and all chat state.
 *
 * Keeping everything on this thread means none of it needs locks. It only schedules: the login,
 * the chat and the connection each do their own work in [Login], [Hub] and [Connection].
 */
internal class Reactor(
    private val hub: Hub,
    private val admission: Admission,
    private val listener: SshListener,
    private val poller: Poller,
    private val logQueue: LogQueue,
    private val clock: () -> Duration,
) {
    private val logins = mutableListOf<Login>()
    private val connections = mutableListOf<Connection>()
    private val connectionsWithInput = ArrayDeque<Connection>()
    private val connectionsWithEvents = ArrayDeque<Connection>()
    private var lastHousekeeping = clock()

    /** Runs on the reactor thread until shutdown is requested. */
    fun run() {
        poller.watch(ShutdownSignal.fd)
        poller.watch(listener.fd)

        var hasMoreWork = false
        while (true) {
            // Sending can run the poll, so signals can have arrived since they were last served.
            val hasWork = hasMoreWork || connectionsWithInput.isNotEmpty() || connectionsWithEvents.isNotEmpty()
            poller.waitForActivity(if (hasWork) POLL_WITHOUT_WAITING else untilHousekeeping())
            if (ShutdownSignal.tryConsumeRequest()) break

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
        val session = listener.acceptOrNull() ?: return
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
        val profile = Profile(ready.nick, ChatColor.entries.random())
        val user = ChatUser(ready.fingerprint, profile, onEvents = { connectionsWithEvents += connection })
        val output = OutputQueue()
        val chat = ChatSession(user, hub, output::enqueue, clock)
        connection = Connection(
            login.session, ready.channel, chat, output, clock,
            onInput = { connectionsWithInput += connection },
        )
        connection.joinChat()
        login.session.joinPoller() // only after joinChat: its reading would otherwise poll the shared context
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
        poller.unwatch(ShutdownSignal.fd)
        poller.unwatch(listener.fd)
        poller.close()
        logQueue.enqueue("Reactor stopped.")
    }
}
