@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.SshChannel
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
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
import libssh.SSH_AGAIN
import libssh.SSH_AUTH_METHOD_PUBLICKEY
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
import platform.posix.NI_NUMERICHOST
import platform.posix.getnameinfo
import platform.posix.getpeername
import platform.posix.size_tVar
import platform.posix.sockaddr
import platform.posix.sockaddr_storage
import platform.posix.socklen_tVar

private const val UNKNOWN_CLIENT_IP = "unknown"

// What a libssh message callback returns when it has dealt with the message, so that no reply is sent.
private const val SSH_MESSAGE_HANDLED = 0

/**
 * The libssh session of one accepted client, and the only owner of its `ssh_session`.
 *
 * It keeps what libssh requires of a session in one place: how the [watcher] watches it during the login and
 * after, how a libssh message becomes a [SshRequest] and is freed once answered, and the order in which
 * everything is freed: out of the watcher first, then its channel, then the session. From the start the watcher
 * watches only its socket. Reactor thread only.
 */
internal class LibSshSession(
    private val handle: ssh_session,
    private val watcher: ActivityWatcher,
) : SshSession {
    // Kept from the start: libssh forgets the fd once the socket fails, yet the watcher still holds it.
    private val fd = ssh_get_fd(handle)
    private var isInWatcher = false
    private var channel: LibSshChannel? = null
    private var request: ssh_message? = null // the one taken last and not answered yet

    override val clientIp: String = clientIpOf(fd)

    override val isConnected: Boolean get() = ssh_is_connected(handle) != 0

    init {
        watcher.watch(fd)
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

    override fun askForSignature() = answer { ssh_message_auth_reply_pk_ok_simple(it) }

    override fun acceptAuth() = answer { ssh_message_auth_reply_success(it, 0) }

    override fun acceptChannelOrNull(): SshChannel? {
        val accepted = ssh_message_channel_request_open_reply_accept(unansweredRequest())
        freeRequest()
        if (accepted == null) return null
        return LibSshChannel(accepted).also { channel = it }
    }

    override fun acceptShell() = answer { ssh_message_channel_request_reply_success(it) }

    override fun refuse() = answer { ssh_message_reply_default(it) }

    override fun discardRequests() {
        ssh_set_message_callback(handle, discardSshMessage, null)
    }

    override fun joinWatcher() {
        watcher.unwatch(fd)
        watcher.watch(handle)
        isInWatcher = true
    }

    override fun close() {
        freeRequest()
        if (isInWatcher) watcher.unwatch(handle) else watcher.unwatch(fd)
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
        type.toUInt() == SSH_REQUEST_AUTH -> SshRequest.OtherAuth
        type == SSH_REQUEST_CHANNEL_OPEN.toInt() && subtype == SSH_CHANNEL_SESSION.toInt() -> SshRequest.SessionChannel
        type == SSH_REQUEST_CHANNEL.toInt() && subtype == SSH_CHANNEL_REQUEST_SHELL.toInt() -> SshRequest.Shell
        else -> SshRequest.Other
    }
}

private fun publicKeyAuthOf(sshMessage: ssh_message): SshRequest.PublicKeyAuth =
    when (ssh_message_auth_publickey_state(sshMessage)) {
        SSH_PUBLICKEY_STATE_NONE -> SshRequest.PublicKeyAuth.Probe
        SSH_PUBLICKEY_STATE_VALID -> {
            val username = ssh_message_auth_user(sshMessage)?.toKString()
            val fingerprint = ssh_message_auth_pubkey(sshMessage)?.let(::fingerprintOrNull)
            if (username == null || fingerprint == null) SshRequest.PublicKeyAuth.Unreadable
            else SshRequest.PublicKeyAuth.Signed(username, fingerprint)
        }
        else -> SshRequest.PublicKeyAuth.Unverified
    }

// Computes the SHA256 fingerprint ("SHA256:...") of a public key, or null on failure.
// The signature is already verified by libssh before this is called.
private fun fingerprintOrNull(key: ssh_key): String? = memScoped {
    val hash = alloc<CPointerVar<UByteVar>>()
    val hashLen = alloc<size_tVar>()

    if (ssh_get_publickey_hash(key, ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash.ptr, hashLen.ptr) != SSH_OK) {
        return@memScoped null
    }

    val fp = ssh_get_fingerprint_hash(ssh_publickey_hash_type.SSH_PUBLICKEY_HASH_SHA256, hash.value, hashLen.value)
    val result = fp?.toKString() // copy into a Kotlin String before freeing

    ssh_clean_pubkey_hash(hash.ptr) // free the raw hash bytes
    ssh_string_free_char(fp) // free the libssh-allocated string

    result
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
