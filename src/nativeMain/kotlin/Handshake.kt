@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import libssh.SSH_AGAIN
import libssh.SSH_AUTH_METHOD_PUBLICKEY
import libssh.SSH_CHANNEL_REQUEST_PTY
import libssh.SSH_CHANNEL_REQUEST_SHELL
import libssh.SSH_CHANNEL_SESSION
import libssh.SSH_OK
import libssh.SSH_PUBLICKEY_STATE_NONE
import libssh.SSH_PUBLICKEY_STATE_VALID
import libssh.SSH_REQUEST_AUTH
import libssh.SSH_REQUEST_CHANNEL
import libssh.SSH_REQUEST_CHANNEL_OPEN
import libssh.ssh_channel
import libssh.ssh_channel_close
import libssh.ssh_channel_free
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
import libssh.ssh_message_channel_request_pty_width
import libssh.ssh_message_channel_request_reply_success
import libssh.ssh_message_free
import libssh.ssh_message_get
import libssh.ssh_message_reply_default
import libssh.ssh_message_subtype
import libssh.ssh_message_type
import libssh.ssh_publickey_hash_type
import libssh.ssh_session
import libssh.ssh_set_auth_methods
import libssh.ssh_string_free_char
import platform.posix.size_tVar
import kotlin.time.Clock.System.now
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration

// Generous enough for a user typing a key passphrase, which happens mid-handshake.
private val HANDSHAKE_TIMEOUT = 60.seconds

// Each signed request costs a signature check on the reactor thread.
private const val MAX_AUTH_REQUESTS = 20

// One client's message burst must not hold up the reactor.
private const val MAX_MESSAGES_PER_TICK = 16

/**
 * Where a [Handshake] stands after a step.
 *
 * It gives the event loop one exhaustive answer to act on. [Ready] carries what the chat needs from the finished login.
 */
internal sealed interface HandshakeStatus {
    data object Pending : HandshakeStatus
    data object Failed : HandshakeStatus
    data class Ready(
        val channel: ssh_channel,
        val nick: String,
        val fingerprint: String,
        val columns: Int,
    ) : HandshakeStatus
}

/**
 * The non-blocking login of one connection: key exchange, authentication, channel and shell.
 *
 * It exists so that a slow or silent client can't hold up anyone else: the reactor calls [advance]
 * whenever there's data, and it never waits for more. Reactor thread only.
 */
internal class Handshake(
    val session: ssh_session,
    val peerIp: String,
    private val log: Log,
    private val clock: () -> Duration,
) {
    private enum class Phase { KEY_EXCHANGE, AUTH, CHANNEL_OPEN, SHELL, DONE, FAILED }

    // Kept from the start: libssh forgets the fd once the socket fails, yet the event still holds it.
    val fd: Int = ssh_get_fd(session)

    private var phase = Phase.KEY_EXCHANGE
    private val deadline = clock() + HANDSHAKE_TIMEOUT
    private var nick: String? = null
    private var fingerprint: String? = null
    private var authRequests = 0
    private var channel: ssh_channel? = null
    private var columns = DEFAULT_TERMINAL_COLUMNS

    /** Whether the client has run out of time to finish logging in. */
    val expired: Boolean get() = clock() >= deadline

    /** True if the last advance() stopped at its message budget, with more possibly queued. */
    var hasMoreWork = false
        private set

    /** Does whatever the client's data so far allows, without ever waiting for more. */
    fun advance(): HandshakeStatus {
        hasMoreWork = false
        if (phase == Phase.KEY_EXCHANGE) {
            when (ssh_handle_key_exchange(session)) {
                SSH_OK -> {
                    ssh_set_auth_methods(session, SSH_AUTH_METHOD_PUBLICKEY.toInt())
                    phase = Phase.AUTH
                }
                SSH_AGAIN -> return if (ssh_is_connected(session) == 0) HandshakeStatus.Failed
                                    else HandshakeStatus.Pending
                else -> {
                    log.write("kex error: ${ssh_get_error(session)?.toKString()}")
                    return HandshakeStatus.Failed
                }
            }
        }

        repeat(MAX_MESSAGES_PER_TICK) {
            // Null means "nothing queued yet" unless the connection is gone.
            val msg = ssh_message_get(session)
                ?: return if (ssh_is_connected(session) == 0) HandshakeStatus.Failed
                          else HandshakeStatus.Pending
            handle(msg)
            ssh_message_free(msg)
            when (phase) {
                Phase.DONE -> return HandshakeStatus.Ready(
                    channel!!, cleanNick(nick!!, fingerprint!!), fingerprint!!, columns
                )
                Phase.FAILED -> return HandshakeStatus.Failed
                else -> {}
            }
        }
        hasMoreWork = true
        return HandshakeStatus.Pending
    }

    /** Abandons an unfinished handshake. The caller removes the fd from the event first. */
    fun close() {
        channel?.let {
            ssh_channel_close(it)
            ssh_channel_free(it)
        }
        ssh_disconnect(session)
        ssh_free(session)
    }

    private fun handle(msg: ssh_message) {
        when (phase) {
            Phase.AUTH -> handleAuth(msg)
            Phase.CHANNEL_OPEN -> handleChannelOpen(msg)
            Phase.SHELL -> handleShell(msg)
            else -> ssh_message_reply_default(msg)
        }
    }

    private fun handleAuth(msg: ssh_message) {
        if (ssh_message_type(msg).toUInt() != SSH_REQUEST_AUTH ||
            ssh_message_subtype(msg) != SSH_AUTH_METHOD_PUBLICKEY.toInt()) {
            ssh_message_reply_default(msg)
            return
        }
        if (++authRequests > MAX_AUTH_REQUESTS) {
            phase = Phase.FAILED
            return
        }
        nick = ssh_message_auth_user(msg)?.toKString()
        val key = ssh_message_auth_pubkey(msg)
        when (ssh_message_auth_publickey_state(msg)) {
            SSH_PUBLICKEY_STATE_NONE ->
                ssh_message_auth_reply_pk_ok_simple(msg) // probe → ask for signature
            SSH_PUBLICKEY_STATE_VALID -> {
                val name = nick
                val fp = key?.let(::fingerprintOf) // signature already verified
                if (name == null || fp == null) {
                    phase = Phase.FAILED
                    return
                }
                ssh_message_auth_reply_success(msg, 0)
                fingerprint = fp
                val cleanName = cleanNick(name, fp) // the username is attacker-controlled
                log.write("${now()};Connect;${logField(cleanName)};$fp")
                phase = Phase.CHANNEL_OPEN
            }
            else -> ssh_message_reply_default(msg)
        }
    }

    private fun handleChannelOpen(msg: ssh_message) {
        if (ssh_message_type(msg) == SSH_REQUEST_CHANNEL_OPEN.toInt() &&
            ssh_message_subtype(msg) == SSH_CHANNEL_SESSION.toInt()) {
            channel = ssh_message_channel_request_open_reply_accept(msg)
            phase = if (channel != null) Phase.SHELL else Phase.FAILED
        } else ssh_message_reply_default(msg)
    }

    // Accepts pty + shell; the shell request means the session is interactive.
    private fun handleShell(msg: ssh_message) {
        val sub = ssh_message_subtype(msg)
        if (ssh_message_type(msg) == SSH_REQUEST_CHANNEL.toInt() &&
            (sub == SSH_CHANNEL_REQUEST_PTY.toInt() || sub == SSH_CHANNEL_REQUEST_SHELL.toInt())) {
            if (sub == SSH_CHANNEL_REQUEST_PTY.toInt()) {
                columns = usableColumns(ssh_message_channel_request_pty_width(msg))
            }
            ssh_message_channel_request_reply_success(msg)
            if (sub == SSH_CHANNEL_REQUEST_SHELL.toInt()) phase = Phase.DONE
        } else ssh_message_reply_default(msg)
    }

    // Computes the SHA256 fingerprint ("SHA256:...") of a public key, or null on failure.
    // The signature is already verified by libssh before this is called.
    private fun fingerprintOf(key: ssh_key): String? = memScoped {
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
}
