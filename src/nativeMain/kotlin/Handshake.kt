@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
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
import libssh.ssh_channel_request_send_exit_status
import libssh.ssh_channel_write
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

private const val EXIT_STATUS_REFUSED = 1

/**
 * Where a [Handshake] stands after a step.
 *
 * It gives the event loop one exhaustive answer to act on. [Ready] carries what the chat needs from
 * the finished login, [Dropped] says which rule the client broke, and [Failed] means the connection
 * itself is gone.
 */
internal sealed interface HandshakeStatus {
    data object Pending : HandshakeStatus
    data object Failed : HandshakeStatus
    data class Dropped(val reason: DropReason) : HandshakeStatus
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
 * whenever there's data, and it never waits for more. It also enforces the login rules, which it
 * checks at the shell request because only then can the client be told why it's refused.
 * Reactor thread only.
 */
internal class Handshake(
    val session: ssh_session,
    val peerIp: String,
    private val log: Log,
    private val clock: () -> Duration,
) {
    /** What the login has established so far: each step holds exactly what it needs. */
    private sealed interface Phase {
        data object KeyExchange : Phase
        data class Auth(val requests: Int = 0) : Phase
        data class ChannelOpen(val rawName: String, val fingerprint: String) : Phase
        data class Shell(
            val rawName: String,
            val fingerprint: String,
            val channel: ssh_channel,
            val columns: Int? = null, // null until the client asks for a pty
        ) : Phase
        data class Ended(val status: HandshakeStatus, val channel: ssh_channel?) : Phase
    }

    /** Kept from the start: libssh forgets the fd once the socket fails, yet the event still holds it. */
    val fd: Int = ssh_get_fd(session)

    private val deadline = clock() + HANDSHAKE_TIMEOUT
    private var phase: Phase = Phase.KeyExchange

    /** True if the last [advance] stopped at its message budget, with more possibly queued. */
    var hasMoreWork = false
        private set

    /** Does whatever the client's data so far allows, without ever waiting for more. */
    fun advance(): HandshakeStatus {
        hasMoreWork = false
        if (clock() >= deadline) return HandshakeStatus.Dropped(DropReason.LOGIN_TIMEOUT).also(::end)
        if (phase == Phase.KeyExchange) {
            when (ssh_handle_key_exchange(session)) {
                SSH_OK -> {
                    ssh_set_auth_methods(session, SSH_AUTH_METHOD_PUBLICKEY.toInt())
                    phase = Phase.Auth()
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
            (phase as? Phase.Ended)?.let { return it.status }
        }
        hasMoreWork = true
        return HandshakeStatus.Pending
    }

    /** Abandons an unfinished handshake. The caller removes the fd from the event first. */
    fun close() {
        openChannel()?.let {
            ssh_channel_close(it)
            ssh_channel_free(it)
        }
        ssh_disconnect(session)
        ssh_free(session)
    }

    private fun openChannel(): ssh_channel? = when (val current = phase) {
        is Phase.Shell -> current.channel
        is Phase.Ended -> current.channel
        Phase.KeyExchange, is Phase.Auth, is Phase.ChannelOpen -> null
    }

    private fun end(status: HandshakeStatus) {
        phase = Phase.Ended(status, openChannel())
    }

    private fun handle(msg: ssh_message) {
        when (val current = phase) {
            is Phase.Auth -> handleAuth(msg, current)
            is Phase.ChannelOpen -> handleChannelOpen(msg, current)
            is Phase.Shell -> handleShell(msg, current)
            Phase.KeyExchange, is Phase.Ended -> ssh_message_reply_default(msg)
        }
    }

    private fun handleAuth(msg: ssh_message, auth: Phase.Auth) {
        if (ssh_message_type(msg).toUInt() != SSH_REQUEST_AUTH ||
            ssh_message_subtype(msg) != SSH_AUTH_METHOD_PUBLICKEY.toInt()) {
            ssh_message_reply_default(msg)
            return
        }
        if (auth.requests >= MAX_AUTH_REQUESTS) {
            end(HandshakeStatus.Dropped(DropReason.TOO_MANY_LOGIN_ATTEMPTS))
            return
        }
        phase = auth.copy(requests = auth.requests + 1)
        when (ssh_message_auth_publickey_state(msg)) {
            SSH_PUBLICKEY_STATE_NONE ->
                ssh_message_auth_reply_pk_ok_simple(msg) // probe → ask for signature
            SSH_PUBLICKEY_STATE_VALID -> {
                val name = ssh_message_auth_user(msg)?.toKString()
                val fingerprint = ssh_message_auth_pubkey(msg)?.let(::fingerprintOf) // signature already verified
                if (name == null || fingerprint == null) {
                    end(HandshakeStatus.Failed)
                    return
                }
                ssh_message_auth_reply_success(msg, 0)
                log.write("${now()};Connect;${logField(cleanNick(name, fingerprint))};$fingerprint")
                phase = Phase.ChannelOpen(name, fingerprint)
            }
            else -> ssh_message_reply_default(msg)
        }
    }

    private fun handleChannelOpen(msg: ssh_message, open: Phase.ChannelOpen) {
        if (ssh_message_type(msg) != SSH_REQUEST_CHANNEL_OPEN.toInt() ||
            ssh_message_subtype(msg) != SSH_CHANNEL_SESSION.toInt()) {
            ssh_message_reply_default(msg)
            return
        }
        val channel = ssh_message_channel_request_open_reply_accept(msg)
        if (channel == null) end(HandshakeStatus.Failed)
        else phase = Phase.Shell(open.rawName, open.fingerprint, channel)
    }

    private fun handleShell(msg: ssh_message, shell: Phase.Shell) {
        val subtype = ssh_message_subtype(msg)
        when {
            ssh_message_type(msg) != SSH_REQUEST_CHANNEL.toInt() -> ssh_message_reply_default(msg)
            subtype == SSH_CHANNEL_REQUEST_PTY.toInt() -> {
                phase = shell.copy(columns = usableColumns(ssh_message_channel_request_pty_width(msg)))
                ssh_message_channel_request_reply_success(msg)
            }
            subtype == SSH_CHANNEL_REQUEST_SHELL.toInt() -> {
                ssh_message_channel_request_reply_success(msg)
                enterChat(shell)
            }
            else -> ssh_message_reply_default(msg)
        }
    }

    // The login rules: everything is known by now, and there's a channel to tell the client on.
    private fun enterChat(shell: Phase.Shell) {
        val columns = shell.columns
        when {
            !isValidName(shell.rawName) -> refuse(shell.channel, DropReason.INVALID_NAME)
            columns == null -> refuse(shell.channel, DropReason.NO_TERMINAL)
            else -> {
                val nick = cleanNick(shell.rawName, shell.fingerprint)
                end(HandshakeStatus.Ready(shell.channel, nick, shell.fingerprint, columns))
            }
        }
    }

    private fun refuse(channel: ssh_channel, reason: DropReason) {
        val bytes = "${reason.userMessage}$CRLF".encodeToByteArray()
        bytes.usePinned { ssh_channel_write(channel, it.addressOf(0), bytes.size.convert()) }
        ssh_channel_request_send_exit_status(channel, EXIT_STATUS_REFUSED)
        end(HandshakeStatus.Dropped(reason))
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
