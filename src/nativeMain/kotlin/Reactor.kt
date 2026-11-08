@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.native.ShutdownSignal
import io.github.dandidev.sshc.native.SshListener
import kotlinx.cinterop.*
import libssh.*
import platform.posix.NI_MAXHOST
import platform.posix.NI_NUMERICHOST
import platform.posix.POLLIN
import platform.posix.getnameinfo
import platform.posix.getpeername
import platform.posix.sockaddr
import platform.posix.sockaddr_storage
import platform.posix.socklen_tVar
import kotlin.time.Clock.System.now as wallClockNow
import kotlin.time.Duration

// How often to check what gives no signal: dropped sockets, deadlines and output that had no room.
private const val HOUSEKEEPING_INTERVAL_MS = 500L
private const val POLL_WITHOUT_WAITING = 0
private const val SHUTDOWN_NOTICE = "$CRLF* server shutting down$CRLF"
private const val UNKNOWN_CLIENT_IP = "unknown"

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
    private val logQueue: LogQueue,
    private val clock: () -> Duration,
) {
    private val poller = ssh_event_new()
    private val logins = mutableListOf<Login>()
    private val connections = mutableListOf<Connection>()
    private val connectionsWithInput = ArrayDeque<Connection>()
    private val connectionsWithEvents = ArrayDeque<Connection>()
    private var lastHousekeeping = clock()

    /** Runs on the reactor thread until shutdown is requested. */
    fun run() {
        ssh_event_add_fd(poller, ShutdownSignal.fd, POLLIN.toShort(), onReadable, null)
        ssh_event_add_fd(poller, listener.fd, POLLIN.toShort(), onReadable, null)

        var hasMoreWork = false
        while (true) {
            // Sending can run the poll, so signals can have arrived since they were last served.
            val hasWork = hasMoreWork || connectionsWithInput.isNotEmpty() || connectionsWithEvents.isNotEmpty()
            ssh_event_dopoll(poller, if (hasWork) POLL_WITHOUT_WAITING else untilHousekeeping())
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
        val ip = clientIpOf(session)
        val fromIp = logins.count { it.clientIp == ip } + connections.count { it.clientIp == ip }
        val total = logins.size + connections.size
        if (!admission.tryAdmit(ip, totalConnections = total, connectionsFromIp = fromIp, now = clock())) {
            logDrop(ip, DropReason.TOO_MANY_CONNECTIONS)
            ssh_disconnect(session)
            ssh_free(session)
            return
        }
        val login = Login(session, ip, logQueue, clock)
        if (login.advance() != LoginStatus.Pending) {
            login.close()
            return
        }
        // A session still logging in stays out of the poller: libssh would poll the shared context
        // from ssh_message_get and blame this session for any other session's socket error.
        // The poller only watches the fd, to wake the loop; advance() does the actual reading.
        ssh_event_add_fd(poller, login.fd, POLLIN.toShort(), onReadable, null)
        logins += login
    }

    // True if a login has more to do right away, without waiting for its socket.
    private fun advanceLogins(): Boolean {
        val pending = logins.iterator()
        while (pending.hasNext()) {
            val login = pending.next()
            when (val status = login.advance()) {
                LoginStatus.Pending -> continue
                LoginStatus.Failed -> closeLogin(login)
                is LoginStatus.Dropped -> {
                    logDrop(login.clientIp, status.reason)
                    closeLogin(login)
                }
                is LoginStatus.Ready -> {
                    ssh_event_remove_fd(poller, login.fd)
                    connections += createConnection(login, status)
                    ssh_event_add_session(poller, login.session)
                }
            }
            pending.remove()
        }
        return logins.any { it.hasMoreWork }
    }

    private fun closeLogin(login: Login) {
        ssh_event_remove_fd(poller, login.fd)
        login.close()
    }

    private fun logDrop(ip: String, reason: DropReason) = logQueue.enqueue("${wallClockNow()};Drop;${reason.name};$ip")

    private fun createConnection(login: Login, ready: LoginStatus.Ready): Connection {
        lateinit var connection: Connection
        val profile = Profile(ready.nick, ChatColor.entries.random())
        val user = ChatUser(ready.fingerprint, profile, onEvents = { connectionsWithEvents += connection })
        connection = Connection(
            login.session, ready.channel, login.clientIp, user, hub, clock,
            onInput = { connectionsWithInput += connection },
        )
        connection.joinChat()
        return connection
    }

    // Only those signalled before this started, as in serveEvents.
    private fun serveInputs() {
        repeat(connectionsWithInput.size) {
            val connection = connectionsWithInput.removeFirst()
            if (!connection.isReleased) {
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
            connection.close(poller)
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
        logins.forEach(::closeLogin)
        logins.clear()
        for (connection in connections) {
            connection.enqueueOutput(SHUTDOWN_NOTICE)
            connection.sendOutput()
            connection.close(poller)
        }
        connections.clear()
        ssh_event_remove_fd(poller, ShutdownSignal.fd)
        ssh_event_remove_fd(poller, listener.fd)
        ssh_event_free(poller)
        logQueue.enqueue("Reactor stopped.")
    }
}

// Numeric address of the connected client; limits count "unknown" clients as one source.
private fun clientIpOf(session: ssh_session): String = memScoped {
    val addr = alloc<sockaddr_storage>()
    val addrLen = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_storage>().convert() }
    val host = allocArray<ByteVar>(NI_MAXHOST)
    val sa = addr.ptr.reinterpret<sockaddr>()
    if (getpeername(ssh_get_fd(session), sa, addrLen.ptr) != 0 ||
        getnameinfo(sa, addrLen.value, host, NI_MAXHOST.convert(), null, 0u, NI_NUMERICHOST) != 0) {
        return@memScoped UNKNOWN_CLIENT_IP
    }
    host.toKString()
}

// Returning from the poll is all that's needed: the loop does the reading and accepting itself.
private val onReadable = staticCFunction { _: Int, _: Int, _: COpaquePointer? -> 0 }
