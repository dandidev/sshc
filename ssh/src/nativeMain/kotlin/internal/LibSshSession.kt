@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.RawUsername
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import libssh.SSH_AGAIN
import libssh.SSH_AUTH_METHOD_PASSWORD
import libssh.SSH_AUTH_METHOD_PUBLICKEY
import libssh.SSH_CHANNEL_REQUEST_EXEC
import libssh.SSH_CHANNEL_REQUEST_SHELL
import libssh.SSH_CHANNEL_SESSION
import libssh.SSH_OK
import libssh.SSH_PUBLICKEY_STATE_NONE
import libssh.SSH_PUBLICKEY_STATE_VALID
import libssh.SSH_REQUEST_AUTH
import libssh.SSH_REQUEST_CHANNEL
import libssh.SSH_REQUEST_CHANNEL_OPEN
import libssh.ssh_clean_pubkey_hash
import libssh.ssh_disconnect
import libssh.ssh_free
import libssh.ssh_get_error
import libssh.ssh_get_fd
import libssh.ssh_get_fingerprint_hash
import libssh.ssh_get_publickey_hash
import libssh.ssh_handle_key_exchange
import libssh.ssh_is_connected
import libssh.ssh_key
import libssh.ssh_message
import libssh.ssh_message_auth_pubkey
import libssh.ssh_message_auth_publickey_state
import libssh.ssh_message_auth_reply_pk_ok_simple
import libssh.ssh_message_auth_reply_success
import libssh.ssh_message_auth_user
import libssh.ssh_message_channel_request_open_reply_accept
import libssh.ssh_message_channel_request_reply_success
import libssh.ssh_message_free
import libssh.ssh_message_get
import libssh.ssh_message_reply_default
import libssh.ssh_message_subtype
import libssh.ssh_message_type
import libssh.ssh_publickey_hash_type
import libssh.ssh_session
import libssh.ssh_set_auth_methods
import libssh.ssh_set_message_callback
import libssh.ssh_string_free_char
import platform.posix.NI_MAXHOST
import platform.posix.NI_MAXSERV
import platform.posix.NI_NUMERICHOST
import platform.posix.NI_NUMERICSERV
import platform.posix.getnameinfo
import platform.posix.getpeername
import platform.posix.size_tVar
import platform.posix.sockaddr
import platform.posix.sockaddr_storage
import platform.posix.socklen_tVar

private const val UNKNOWN_CLIENT_ADDRESS = "unknown"

// What a libssh message callback returns when it has dealt with the message, so that no reply is sent.
private const val SSH_MESSAGE_HANDLED = 0

/**
 * The libssh [SshSession], the only owner of one client's `ssh_session`. It turns libssh messages into
 * [SshRequest]s, and frees everything in order: out of the [poller], the channel, then the session. Reactor
 * thread only.
 */
internal class LibSshSession(
    private val handle: ssh_session,
    private val poller: Poller,
) : SshSession {
    /** The client's socket, whose options [SshAcceptor] sets. Kept from the start: libssh forgets it once the socket fails, yet the poller still holds it. */
    internal val fd = ssh_get_fd(handle)
    private var isInPoller = false
    private var channel: LibSshChannel? = null
    private var request: ssh_message? = null // the one taken last and not answered yet

    override val clientAddress: String = clientAddressOf(fd)

    override val isConnected: Boolean get() = ssh_is_connected(handle) != 0

    override val lastError: String? get() = ssh_get_error(handle)?.toKString()?.takeIf { it.isNotBlank() }

    init {
        poller.addFd(fd)
    }

    override fun continueKeyExchange(): KeyExchangeStatus = when (ssh_handle_key_exchange(handle)) {
        SSH_OK -> KeyExchangeStatus.Done
        SSH_AGAIN -> KeyExchangeStatus.Pending
        else -> KeyExchangeStatus.Failed(ssh_get_error(handle)?.toKString())
    }

    override fun allowOnlyPublicKeyAuth() {
        ssh_set_auth_methods(handle, SSH_AUTH_METHOD_PUBLICKEY.toInt())
    }

    override fun nextRequestOrNull(): SshRequest? {
        freeRequest()
        val sshMessage = ssh_message_get(handle) ?: return null
        request = sshMessage
        return requestOf(sshMessage)
    }

    override fun requestSignature() = answer { ssh_message_auth_reply_pk_ok_simple(it) }

    override fun acceptAuthentication() = answer { ssh_message_auth_reply_success(it, 0) }

    override fun acceptChannelOrNull(): SshChannel? {
        val accepted = ssh_message_channel_request_open_reply_accept(unansweredRequest())
        freeRequest()
        if (accepted == null) return null
        return LibSshChannel(accepted, poller).also { channel = it }
    }

    override fun acceptShell() = answer { ssh_message_channel_request_reply_success(it) }

    override fun rejectRequest() = answer { ssh_message_reply_default(it) }

    override fun discardFurtherRequests() {
        ssh_set_message_callback(handle, discardSshMessage, null)
    }

    override fun startReading(listener: ChannelListener) {
        val channel = checkNotNull(channel) { "no channel to read" }
        channel.setListener(listener)
        // Reading can poll, and only before joining is the poll this session's own.
        while (true) {
            val bytes = channel.readAvailableOrNull() ?: break
            listener.onData(bytes)
        }
        if (channel.isEof) listener.onEof()
        joinPoller()
    }

    /**
     * Lets the shared [Poller] serve the whole session, where until now it only watched the socket. Only once the login
     * is over: libssh polls the shared context while a login reads its requests, and would blame this session for any
     * other session's socket error.
     */
    fun joinPoller() {
        poller.removeFd(fd)
        poller.addSession(handle)
        isInPoller = true
    }

    /** Reads what is waiting on the sessions in the shared [Poller], without waiting. */
    fun pollNow() = poller.waitForEvents(0)

    override fun close() {
        freeRequest()
        if (isInPoller) poller.removeSession(handle) else poller.removeFd(fd)
        channel?.close()
        ssh_disconnect(handle)
        ssh_free(handle)
    }

    private inline fun answer(reply: (ssh_message) -> Unit) {
        reply(unansweredRequest())
        freeRequest()
    }

    private fun unansweredRequest(): ssh_message = checkNotNull(request) { "no request to answer" }

    private fun freeRequest() {
        request?.let(::ssh_message_free)
        request = null
    }
}

private fun requestOf(sshMessage: ssh_message): SshRequest {
    val type = ssh_message_type(sshMessage)
    val subtype = ssh_message_subtype(sshMessage)
    return when {
        type.toUInt() == SSH_REQUEST_AUTH && subtype == SSH_AUTH_METHOD_PUBLICKEY.toInt() -> publicKeyAuthOf(sshMessage)
        type.toUInt() == SSH_REQUEST_AUTH && subtype == SSH_AUTH_METHOD_PASSWORD.toInt() -> SshRequest.PasswordAuth(usernameOf(sshMessage))
        type.toUInt() == SSH_REQUEST_AUTH -> SshRequest.OtherAuthMethod(usernameOf(sshMessage))
        type == SSH_REQUEST_CHANNEL_OPEN.toInt() && subtype == SSH_CHANNEL_SESSION.toInt() -> SshRequest.SessionChannel
        type == SSH_REQUEST_CHANNEL.toInt() && subtype == SSH_CHANNEL_REQUEST_SHELL.toInt() -> SshRequest.ShellRequest
        type == SSH_REQUEST_CHANNEL.toInt() && subtype == SSH_CHANNEL_REQUEST_EXEC.toInt() -> SshRequest.ExecRequest
        else -> SshRequest.Other
    }
}

private fun publicKeyAuthOf(sshMessage: ssh_message): SshRequest.PublicKeyAuth =
    when (ssh_message_auth_publickey_state(sshMessage)) {
        SSH_PUBLICKEY_STATE_NONE -> SshRequest.PublicKeyAuth.KeyQuery(usernameOf(sshMessage))
        SSH_PUBLICKEY_STATE_VALID -> {
            val username = usernameOrNull(sshMessage)
            val fingerprint = ssh_message_auth_pubkey(sshMessage)?.let(::fingerprintOrNull)
            if (username == null || fingerprint == null) SshRequest.PublicKeyAuth.Unreadable
            else SshRequest.PublicKeyAuth.SignedKey(username, fingerprint)
        }
        else -> SshRequest.PublicKeyAuth.Unverified(usernameOf(sshMessage))
    }

// Empty if libssh gives no user name, so that a request without one still reaches the log.
private fun usernameOf(sshMessage: ssh_message): RawUsername = usernameOrNull(sshMessage) ?: RawUsername(ByteArray(0))

// The bytes as the client sent them, not decoded, so that what isn't UTF-8 survives.
private fun usernameOrNull(sshMessage: ssh_message): RawUsername? =
    ssh_message_auth_user(sshMessage)?.let { RawUsername(bytesOf(it)) }

// The bytes of a C string, up to its terminating zero; the posix strlen binding takes only a Kotlin String.
private fun bytesOf(text: CPointer<ByteVar>): ByteArray {
    var length = 0
    while (text[length] != 0.toByte()) length++
    return text.readBytes(length)
}

// libssh has verified the signature before this is called.
private fun fingerprintOrNull(key: ssh_key): String? = memScoped {
    val hash = alloc<CPointerVar<UByteVar>>()
    val hashLen = alloc<size_tVar>()

    if (ssh_get_publickey_hash(key, ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash.ptr, hashLen.ptr) != SSH_OK) {
        return@memScoped null
    }

    val fp = ssh_get_fingerprint_hash(ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash.value, hashLen.value)
    val result = fp?.toKString() // copied before freeing

    ssh_clean_pubkey_hash(hash.ptr)
    ssh_string_free_char(fp)

    result
}

// `ip:port`, an IPv6 address in brackets, so that the port can't be read as part of it; "unknown" if it can't be read.
private fun clientAddressOf(fd: Int): String = memScoped {
    val addr = alloc<sockaddr_storage>()
    val addrLen = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_storage>().convert() }
    val host = allocArray<ByteVar>(NI_MAXHOST)
    val port = allocArray<ByteVar>(NI_MAXSERV)
    val sa = addr.ptr.reinterpret<sockaddr>()
    if (getpeername(fd, sa, addrLen.ptr) != 0 ||
        getnameinfo(sa, addrLen.value, host, NI_MAXHOST.convert(), port, NI_MAXSERV.convert(), NI_NUMERICHOST or NI_NUMERICSERV) != 0) {
        return@memScoped UNKNOWN_CLIENT_ADDRESS
    }
    val ip = host.toKString()
    if (':' in ip) "[$ip]:${port.toKString()}" else "$ip:${port.toKString()}"
}

// Without a callback libssh keeps every request it gets after the login, such as opening another channel,
// until someone takes it, and here no one does. Replying would add output that a client can leave unread.
private val discardSshMessage = staticCFunction { _: ssh_session?, _: ssh_message?, _: COpaquePointer? -> SSH_MESSAGE_HANDLED }
