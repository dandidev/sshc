@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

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
import kotlin.time.Clock.System.now
import kotlin.time.Duration

// How often to check what gives no signal: dropped sockets, deadlines and output that had no room.
private const val HOUSEKEEPING_INTERVAL_MS = 500L
private const val POLL_WITHOUT_WAITING = 0
private const val SHUTDOWN_NOTICE = "$CRLF* server shutting down$CRLF"
private const val UNKNOWN_PEER = "unknown"

/**
 * The event loop, and the one thread that owns all libssh sessions and all chat state.
 *
 * Keeping everything on this thread means none of it needs locks. It only schedules: the login,
 * the chat and the connection each do their own work in [Handshake], [Hub] and [Connection].
 */
internal class Reactor(
    private val hub: Hub,
    private val admission: Admission,
    private val server: SshServer,
    private val logQueue: LogQueue,
    private val clock: () -> Duration,
) {
    private val event = ssh_event_new()
    private val handshakes = mutableListOf<Handshake>()
    private val connections = mutableListOf<Connection>()
    private val connectionsWithInput = ArrayDeque<Connection>()
    private val connectionsWithEvents = ArrayDeque<Connection>()
    private var lastHousekeeping = clock()

    /** Runs on the reactor thread until shutdown is requested. */
    fun run() {
        ssh_event_add_fd(event, ShutdownSignal.fd, POLLIN.toShort(), onReadable, null)
        ssh_event_add_fd(event, server.fd, POLLIN.toShort(), onReadable, null)

        var moreWork = false
        while (true) {
            // Sending can run the poll, so signals can have arrived since they were last served.
            val hasWork = moreWork || connectionsWithInput.isNotEmpty() || connectionsWithEvents.isNotEmpty()
            ssh_event_dopoll(event, if (hasWork) POLL_WITHOUT_WAITING else untilHousekeeping())
            if (ShutdownSignal.requested()) break

            admitNewConnection()
            moreWork = advanceHandshakes()
            serveInputs()                  // before events, so the others see a departure at once
            serveEvents()
            if (untilHousekeeping() == 0) doHousekeeping()
        }

        shutdown()
    }

    // One per round: more waiting ones keep the socket readable, so the next poll returns at once.
    private fun admitNewConnection() {
        val session = server.accept() ?: return
        val ip = peerIpOf(session)
        val fromIp = handshakes.count { it.peerIp == ip } + connections.count { it.peerIp == ip }
        val total = handshakes.size + connections.size
        if (!admission.allows(ip, totalConnections = total, connectionsFromIp = fromIp, now = clock())) {
            logDrop(ip, DropReason.TOO_MANY_CONNECTIONS)
            ssh_disconnect(session)
            ssh_free(session)
            return
        }
        val hs = Handshake(session, ip, logQueue, clock)
        if (hs.advance() != HandshakeStatus.Pending) {
            hs.close()
            return
        }
        // A handshaking session stays out of the event: libssh would poll the shared context
        // from ssh_message_get and blame this session for any other session's socket error.
        // The event only watches the fd, to wake the loop; advance() does the actual reading.
        ssh_event_add_fd(event, hs.fd, POLLIN.toShort(), onReadable, null)
        handshakes += hs
    }

    // True if a handshake has more to do right away, without waiting for its socket.
    private fun advanceHandshakes(): Boolean {
        val pending = handshakes.iterator()
        while (pending.hasNext()) {
            val hs = pending.next()
            when (val status = hs.advance()) {
                HandshakeStatus.Pending -> continue
                HandshakeStatus.Failed -> abandon(hs)
                is HandshakeStatus.Dropped -> {
                    logDrop(hs.peerIp, status.reason)
                    abandon(hs)
                }
                is HandshakeStatus.Ready -> {
                    ssh_event_remove_fd(event, hs.fd)
                    connections += startChat(hs, status)
                    ssh_event_add_session(event, hs.session)
                }
            }
            pending.remove()
        }
        return handshakes.any { it.hasMoreWork }
    }

    private fun abandon(hs: Handshake) {
        ssh_event_remove_fd(event, hs.fd)
        hs.close()
    }

    private fun logDrop(ip: String, reason: DropReason) = logQueue.enqueue("${now()};Drop;${reason.name};$ip")

    private fun startChat(hs: Handshake, ready: HandshakeStatus.Ready): Connection {
        lateinit var connection: Connection
        val profile = Profile(ready.nick, ChatColor.entries.random())
        val user = ChatUser(ready.fingerprint, profile, onEvents = { connectionsWithEvents += connection })
        connection = Connection(
            hs.session, ready.channel, hs.peerIp, user, hub, clock,
            onInput = { connectionsWithInput += connection },
        )
        connection.joinChat()
        return connection
    }

    // Only those signalled before this started, as in serveEvents.
    private fun serveInputs() {
        repeat(connectionsWithInput.size) {
            val connection = connectionsWithInput.removeFirst()
            if (!connection.released) {
                connection.processInput()
                connection.sendOutput()
                finishIfClosed(connection)
            }
        }
    }

    // Only those signalled before this started: sending can't add to this round.
    private fun serveEvents() {
        repeat(connectionsWithEvents.size) {
            val connection = connectionsWithEvents.removeFirst()
            if (!connection.closed) {
                connection.deliverEvents()
                connection.sendOutput()
            }
        }
    }

    private fun finishIfClosed(connection: Connection) {
        connection.refresh()
        if (connection.closed) {
            connection.dropReason?.let { logDrop(connection.peerIp, it) }
            connection.close(event)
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
            finishIfClosed(connection)
        }
    }

    private fun shutdown() {
        handshakes.forEach(::abandon)
        handshakes.clear()
        for (conn in connections) {
            conn.write(SHUTDOWN_NOTICE)
            conn.sendOutput()
            conn.close(event)
        }
        connections.clear()
        ssh_event_remove_fd(event, ShutdownSignal.fd)
        ssh_event_remove_fd(event, server.fd)
        ssh_event_free(event)
        logQueue.enqueue("Reactor stopped.")
    }
}

// Numeric address of the connected peer; limits count "unknown" peers as one source.
private fun peerIpOf(session: ssh_session): String = memScoped {
    val addr = alloc<sockaddr_storage>()
    val addrLen = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_storage>().convert() }
    val host = allocArray<ByteVar>(NI_MAXHOST)
    val sa = addr.ptr.reinterpret<sockaddr>()
    if (getpeername(ssh_get_fd(session), sa, addrLen.ptr) != 0 ||
        getnameinfo(sa, addrLen.value, host, NI_MAXHOST.convert(), null, 0u, NI_NUMERICHOST) != 0) {
        return@memScoped UNKNOWN_PEER
    }
    host.toKString()
}

// Returning from the poll is all that's needed: the loop does the reading and accepting itself.
private val onReadable = staticCFunction { _: Int, _: Int, _: COpaquePointer? -> 0 }
