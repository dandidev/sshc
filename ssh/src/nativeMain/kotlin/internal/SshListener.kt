@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import libssh.SSH_OK
import libssh.ssh_bind_accept
import libssh.ssh_bind_free
import libssh.ssh_bind_get_fd
import libssh.ssh_bind_listen
import libssh.ssh_bind_new
import libssh.ssh_bind_options_e
import libssh.ssh_bind_options_set
import libssh.ssh_free
import libssh.ssh_get_error
import libssh.ssh_get_fd
import libssh.ssh_new
import libssh.ssh_set_blocking
import platform.posix.F_SETFL
import platform.posix.IPPROTO_TCP
import platform.posix.O_NONBLOCK
import platform.posix.POLLIN
import platform.posix.SOL_SOCKET
import platform.posix.SO_KEEPALIVE
import platform.posix.TCP_KEEPCNT
import platform.posix.TCP_KEEPIDLE
import platform.posix.TCP_KEEPINTVL
import platform.posix.TCP_USER_TIMEOUT
import platform.posix.fcntl
import platform.posix.fputs
import platform.posix.listen
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.setsockopt
import platform.posix.stderr

// libssh asks for only 10, and connections wait here whenever the reactor is busy with something else.
private const val LISTEN_BACKLOG = 512

// Together these notice a vanished peer in about 90 seconds, idle or not.
private const val KEEPALIVE_IDLE_SECONDS = 60
private const val KEEPALIVE_INTERVAL_SECONDS = 10
private const val KEEPALIVE_PROBES = 3
private const val UNACKED_DATA_TIMEOUT_MS = 90_000

/**
 * The listening socket.
 *
 * It sets up every accepted socket the way the rest of the server relies on: non-blocking, and
 * able to notice a vanished peer. [LibSshServer] watches [fd] and takes new connections with [acceptOrNull],
 * which the [watcher] watches from then on. What fails is reported through [onError].
 */
internal class SshListener(
    private val port: String,
    private val hostkey: String,
    private val watcher: ActivityWatcher,
    private val onError: (String) -> Unit,
) {
    private val bind = ssh_bind_new() ?: error("ssh_bind_new failed")

    /** The listening socket, for the reactor to poll. */
    val fd: Int get() = ssh_bind_get_fd(bind)

    /** Binds the port and loads the host key. False means the server can't run at all. */
    fun tryListen(): Boolean {
        memScoped {
            ssh_bind_options_set(bind, ssh_bind_options_e.SSH_BIND_OPTIONS_BINDPORT_STR, port.cstr.ptr)
            ssh_bind_options_set(bind, ssh_bind_options_e.SSH_BIND_OPTIONS_HOSTKEY, hostkey.cstr.ptr)
        }
        if (ssh_bind_listen(bind) != SSH_OK) {
            fputs("listen error: ${ssh_get_error(bind)?.toKString()}\n", stderr)
            return false
        }
        fcntl(fd, F_SETFL, O_NONBLOCK) // a connection can vanish between the poll and the accept
        listen(fd, LISTEN_BACKLOG)
        println("Listening on :$port")
        return true
    }

    /** The next waiting connection, or null if there is none. */
    fun acceptOrNull(): SshSession? {
        if (!hasWaitingConnection()) return null
        val session = ssh_new()
        if (session == null) {
            onError("accept error: ssh_new failed")
            return null
        }
        if (ssh_bind_accept(bind, session) != SSH_OK) {
            onError("accept error: ${ssh_get_error(bind)?.toKString()}")
            ssh_free(session)
            return null
        }
        ssh_set_blocking(session, 0)
        // libssh leaves the socket blocking, and a client that stops reading would then stop the reactor.
        fcntl(ssh_get_fd(session), F_SETFL, O_NONBLOCK)
        enableDeadPeerDetection(ssh_get_fd(session))
        return LibSshSession(session, watcher)
    }

    /** Frees the bind, which also closes the listening socket. */
    fun close() = ssh_bind_free(bind)

    private fun hasWaitingConnection(): Boolean = memScoped {
        val listening = alloc<pollfd>()
        listening.fd = fd
        listening.events = POLLIN.toShort()
        poll(listening.ptr, 1u, 0) > 0
    }

    // A peer that vanishes without a FIN (network loss, power cut) looks connected forever, so
    // let the kernel fail the socket: keepalive covers idle links, the user timeout unacked data.
    // Best effort: if a call fails the session still works, only detection is slower.
    private fun enableDeadPeerDetection(fd: Int) {
        fun set(level: Int, option: Int, optValue: Int) = memScoped {
            val v = alloc<IntVar>().apply { value = optValue }
            setsockopt(fd, level, option, v.ptr, sizeOf<IntVar>().convert())
        }
        set(SOL_SOCKET, SO_KEEPALIVE, 1)
        set(IPPROTO_TCP, TCP_KEEPIDLE, KEEPALIVE_IDLE_SECONDS)
        set(IPPROTO_TCP, TCP_KEEPINTVL, KEEPALIVE_INTERVAL_SECONDS)
        set(IPPROTO_TCP, TCP_KEEPCNT, KEEPALIVE_PROBES)
        set(IPPROTO_TCP, TCP_USER_TIMEOUT, UNACKED_DATA_TIMEOUT_MS)
    }
}
