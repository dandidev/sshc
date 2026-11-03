@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.SelfPipe.wake
import kotlinx.cinterop.*
import kotlinx.coroutines.channels.Channel
import libssh.*
import platform.posix.NI_MAXHOST
import platform.posix.NI_NUMERICHOST
import platform.posix.POLLIN
import platform.posix.getnameinfo
import platform.posix.getpeername
import platform.posix.read
import platform.posix.sockaddr
import platform.posix.sockaddr_storage
import platform.posix.socklen_tVar
import kotlin.time.Clock.System.now
import kotlin.time.TimeSource

// The event loop. Owns all libssh sessions and the hub; everything chat-related runs on its thread.
class Reactor(private val hub: Hub, private val admission: Admission) {
    private val incoming = Channel<ssh_session>(Channel.UNLIMITED)  // accept → reactor hand-off
    private val startedAt = TimeSource.Monotonic.markNow()
    private val event = ssh_event_new()
    private val handshakes = mutableListOf<Handshake>()
    private val connections = mutableListOf<Connection>()

    // Called by the accept thread: enqueue the new connection and wake the poll.
    fun submit(session: ssh_session) {
        incoming.trySend(session)
        wake()
    }

    // Runs on the reactor thread until shutdown is requested.
    fun run() {
        // self-pipe for waking the poll; Signals pokes the same pipe on shutdown
        ssh_event_add_fd(event, SelfPipe.readFd, POLLIN.toShort(), onWake, null)
        Signals.install()

        while (!Signals.shutdownRequested) {
            ssh_event_dopoll(event, 500)   // sleeps until socket data, self-pipe wake, or timeout
            if (Signals.shutdownRequested) break

            admitNewConnections()
            advanceHandshakes()
            removeClosedConnections()      // before delivering, so the others see the departure now
            for (conn in connections) conn.chat.deliver()
        }

        shutdown()
    }

    private fun elapsed() = startedAt.elapsedNow()

    private fun admitNewConnections() {
        while (true) {
            val session = incoming.tryReceive().getOrNull() ?: break
            val ip = peerIpOf(session)
            val fromIp = handshakes.count { it.peerIp == ip } + connections.count { it.peerIp == ip }
            if (!admission.allows(ip, handshakes.size + connections.size, fromIp, elapsed())) {
                Log.write("${now()};Reject;$ip")
                ssh_disconnect(session); ssh_free(session)
                continue
            }
            val hs = Handshake(session, ip)
            if (hs.advance() == HandshakeStatus.Failed) {
                hs.close()
                continue
            }
            // A handshaking session stays out of the event: libssh would poll the shared context
            // from ssh_message_get and blame this session for any other session's socket error.
            // The event only watches the fd, to wake the loop; advance() does the actual reading.
            ssh_event_add_fd(event, hs.fd, POLLIN.toShort(), onHandshakeReadable, null)
            handshakes += hs
        }
    }

    private fun advanceHandshakes() {
        val pending = handshakes.iterator()
        while (pending.hasNext()) {
            val hs = pending.next()
            val status = if (hs.expired) {
                Log.write("${now()};Timeout;${hs.peerIp}")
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
            conn.write("\r\n* server shutting down\r\n")
            conn.close(event)
        }
        connections.clear()
        SelfPipe.close()        // reactor owned the read end in its poll; close the pipe
        Log.write("Reactor stopped.")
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
        return@memScoped "unknown"
    }
    host.toKString()
}

// Handshake socket has data: returning from the poll is all that's needed, advance() reads it.
private val onHandshakeReadable = staticCFunction { _: Int, _: Int, _: COpaquePointer? -> 0 }

// wake-fd drain callback — top-level, since staticCFunction can't capture.
private val onWake = staticCFunction { fd: Int, _: Int, _: COpaquePointer? ->
    memScoped { val buf = allocArray<ByteVar>(64); while (read(fd, buf, 64u) > 0) {} }
    0
}
