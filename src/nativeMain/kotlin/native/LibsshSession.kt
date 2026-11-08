@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.native

import io.github.dandidev.sshc.ClientSession
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import libssh.ssh_disconnect
import libssh.ssh_free
import libssh.ssh_get_fd
import libssh.ssh_is_connected
import libssh.ssh_message
import libssh.ssh_message_channel_request_open_reply_accept
import libssh.ssh_session
import libssh.ssh_set_message_callback
import platform.posix.NI_MAXHOST
import platform.posix.NI_NUMERICHOST
import platform.posix.getnameinfo
import platform.posix.getpeername
import platform.posix.sockaddr
import platform.posix.sockaddr_storage
import platform.posix.socklen_tVar

private const val UNKNOWN_CLIENT_IP = "unknown"

// What a libssh message callback returns when it has dealt with the message, so that no reply is sent.
private const val SSH_MESSAGE_HANDLED = 0

/**
 * The libssh session of one accepted client, and the only owner of its `ssh_session`.
 *
 * It keeps what libssh requires of a session in one place: how the [poller] watches it during the login and
 * after, and the order in which it is freed: out of the poller first, then its channel, then the session.
 * From the start the poller watches only its socket.
 * Reactor thread only.
 */
internal class LibsshSession(
    /** The native session, for the calls that haven't moved behind [ClientSession] yet. */
    val handle: ssh_session,
    private val poller: Poller,
) : ClientSession {
    // Kept from the start: libssh forgets the fd once the socket fails, yet the poller still holds it.
    private val fd = ssh_get_fd(handle)
    private var isInPoller = false
    private var channel: LibsshChannel? = null

    override val clientIp: String = clientIpOf(fd)

    override val isConnected: Boolean get() = ssh_is_connected(handle) != 0

    init {
        poller.watch(fd)
    }

    override fun discardRequests() {
        ssh_set_message_callback(handle, discardSshMessage, null)
    }

    override fun joinPoller() {
        poller.unwatch(fd)
        poller.watch(handle)
        isInPoller = true
    }

    /**
     * Accepts the client's request [sshMessage] to open a channel, which this session then owns, or returns
     * null if libssh couldn't open it.
     */
    fun acceptChannelOrNull(sshMessage: ssh_message): LibsshChannel? {
        val accepted = ssh_message_channel_request_open_reply_accept(sshMessage) ?: return null
        return LibsshChannel(accepted).also { channel = it }
    }

    override fun close() {
        if (isInPoller) poller.unwatch(handle) else poller.unwatch(fd)
        channel?.close()
        ssh_disconnect(handle)
        ssh_free(handle)
    }
}

// Numeric address of the connected client; limits count "unknown" clients as one source.
private fun clientIpOf(fd: Int): String = memScoped {
    val addr = alloc<sockaddr_storage>()
    val addrLen = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_storage>().convert() }
    val host = allocArray<ByteVar>(NI_MAXHOST)
    val sa = addr.ptr.reinterpret<sockaddr>()
    if (getpeername(fd, sa, addrLen.ptr) != 0 ||
        getnameinfo(sa, addrLen.value, host, NI_MAXHOST.convert(), null, 0u, NI_NUMERICHOST) != 0) {
        return@memScoped UNKNOWN_CLIENT_IP
    }
    host.toKString()
}

// Without a callback libssh keeps every request it gets after the login, such as opening another channel,
// until someone takes it, and here no one does. Replying would add output that a client can leave unread.
private val discardSshMessage = staticCFunction { _: ssh_session?, _: ssh_message?, _: COpaquePointer? -> SSH_MESSAGE_HANDLED }
