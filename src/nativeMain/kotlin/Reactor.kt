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
import kotlin.time.TimeSource

// Sleep limit for what no fd announces: handshake deadlines.
private const val POLL_TIMEOUT_MS = 500
private const val POLL_WITHOUT_WAITING = 0
private const val SHUTDOWN_NOTICE = "$CRLF* server shutting down$CRLF"
private const val UNKNOWN_PEER = "unknown"

/**
 * The event loop, and the one thread that owns all libssh sessions and all chat state.
 *
 * Keeping everything on this thread means none of it needs locks. It only schedules: the login,
 * the chat and the connection each do their own work in [Handshake], [Hub] and [Connection].
 */
class Reactor(
    private val hub: Hub,
    private val admission: Admission,
    private val server: SshServer,
    private val log: Log,
) {
    private val startedAt = TimeSource.Monotonic.markNow()
    private val event = ssh_event_new()
    private val handshakes = mutableListOf<Handshake>()
    private val connections = mutableListOf<Connection>()

    // Runs on the reactor thread until shutdown is requested.
    fun run() {
        ssh_event_add_fd(event, ShutdownSignal.fd, POLLIN.toShort(), onReadable, null)
        ssh_event_add_fd(event, server.fd, POLLIN.toShort(), onReadable, null)

        var moreWork = false
        while (true) {
            ssh_event_dopoll(event, if (moreWork) POLL_WITHOUT_WAITING else POLL_TIMEOUT_MS)
            if (ShutdownSignal.requested()) break

            admitNewConnection()
            moreWork = advanceHandshakes()
            removeClosedConnections()      // before delivering, so the others see the departure now
            for (conn in connections) conn.deliver()
        }

        shutdown()
    }

    private fun elapsed() = startedAt.elapsedNow()

    // One per round: more waiting ones keep the socket readable, so the next poll returns at once.
    private fun admitNewConnection() {
        val session = server.accept() ?: return
        val ip = peerIpOf(session)
        val fromIp = handshakes.count { it.peerIp == ip } + connections.count { it.peerIp == ip }
        if (!admission.allows(ip, handshakes.size + connections.size, fromIp, elapsed())) {
            log.write("${now()};Reject;$ip")
            ssh_disconnect(session); ssh_free(session)
            return
        }
        val hs = Handshake(session, ip, log)
        if (hs.advance() == HandshakeStatus.Failed) {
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
            val status = if (hs.expired) {
                log.write("${now()};Timeout;${hs.peerIp}")
                HandshakeStatus.Failed
            } else hs.advance()
            when (status) {
                HandshakeStatus.Pending -> continue
                HandshakeStatus.Failed -> {
                    ssh_event_remove_fd(event, hs.fd)
                    hs.close()
                }
                is HandshakeStatus.Ready -> {
                    ssh_event_remove_fd(event, hs.fd)
                    ssh_event_add_session(event, hs.session)
                    connections += startChat(hs, status)
                }
            }
            pending.remove()
        }
        return handshakes.any { it.hasMoreWork }
    }

    private fun startChat(hs: Handshake, ready: HandshakeStatus.Ready): Connection {
        val user = ChatUser(ready.fingerprint, Profile(ready.nick, ChatColor.entries.random()))
        val conn = Connection(hs.session, ready.channel, hs.peerIp, user, ready.columns, hub, ::elapsed)
        conn.chat.join() // settles the final nick and queues the welcome
        return conn
    }

    private fun removeClosedConnections() {
        val all = connections.iterator()
        while (all.hasNext()) {
            val conn = all.next()
            conn.checkAlive()
            if (conn.chat.quitRequested) conn.chat.leave() // gone from the chat, even if still closing
            if (conn.closed) {
                conn.chat.leave()
                conn.close(event)
                all.remove()
            }
        }
    }

    private fun shutdown() {
        for (hs in handshakes) {
            ssh_event_remove_fd(event, hs.fd)
            hs.close()
        }
        handshakes.clear()
        for (conn in connections) {
            conn.write(SHUTDOWN_NOTICE)
            conn.close(event)
        }
        connections.clear()
        ssh_event_remove_fd(event, ShutdownSignal.fd)
        ssh_event_remove_fd(event, server.fd)
        ssh_event_free(event)
        log.write("Reactor stopped.")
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
