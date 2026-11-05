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
import kotlin.time.Clock.System.now as wallClockNow
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration

// Generous enough for a user typing a key passphrase, which happens mid-login.
private val LOGIN_TIMEOUT = 60.seconds

// Each signed request costs a signature check on the reactor thread.
private const val MAX_AUTH_REQUESTS = 20

// One client's message burst must not hold up the reactor.
private const val MAX_SSH_MESSAGES_PER_ROUND = 16

private const val EXIT_STATUS_REFUSED = 1

/**
 * Where a [Login] stands after a step.
 *
 * It gives the event loop one exhaustive answer to act on. [Ready] carries what the chat needs from
 * the finished login, [Dropped] says which rule the client broke, and [Failed] means the connection
 * itself is gone.
 */
internal sealed interface LoginStatus {
    data object Pending : LoginStatus
    data object Failed : LoginStatus
    data class Dropped(val reason: DropReason) : LoginStatus
    data class Ready(
        val channel: ssh_channel,
        val nick: String,
        val fingerprint: String,
    ) : LoginStatus
}

/**
 * The non-blocking login of one connection: key exchange, authentication, channel and shell.
 *
 * It exists so that a slow or silent client can't hold up anyone else: the reactor calls [advance]
 * whenever there's data, and it never waits for more. It also enforces the login rules, which it
 * checks at the shell request because only then can the client be told why it's refused.
 * Reactor thread only.
 */
internal class Login(
    val session: ssh_session,
    val clientIp: String,
    private val logQueue: LogQueue,
    private val clock: () -> Duration,
) {
    /** What the login has established so far: each step holds exactly what it needs. */
    private sealed interface Phase {
        data object KeyExchange : Phase
        data class Auth(val requests: Int = 0) : Phase
        data class ChannelOpen(val username: String, val fingerprint: String) : Phase
        data class Shell(
            val username: String,
            val fingerprint: String,
            val channel: ssh_channel,
        ) : Phase
        data class Ended(val status: LoginStatus, val channel: ssh_channel?) : Phase
    }

    /** Kept from the start: libssh forgets the fd once the socket fails, yet the poller still holds it. */
    val fd: Int = ssh_get_fd(session)

    private val deadline = clock() + LOGIN_TIMEOUT
    private var phase: Phase = Phase.KeyExchange

    /** True if the last [advance] stopped at its message budget, with more possibly queued. */
    var hasMoreWork = false
        private set

    /** Does whatever the client's data so far allows, without ever waiting for more. */
    fun advance(): LoginStatus {
        hasMoreWork = false
        if (clock() >= deadline) return LoginStatus.Dropped(DropReason.LOGIN_TIMEOUT).also(::end)
        if (phase == Phase.KeyExchange) {
            when (ssh_handle_key_exchange(session)) {
                SSH_OK -> {
                    ssh_set_auth_methods(session, SSH_AUTH_METHOD_PUBLICKEY.toInt())
                    phase = Phase.Auth()
                }
                SSH_AGAIN -> return if (ssh_is_connected(session) == 0) LoginStatus.Failed
                                    else LoginStatus.Pending
                else -> {
                    logQueue.enqueue("kex error: ${ssh_get_error(session)?.toKString()}")
                    return LoginStatus.Failed
                }
            }
        }

        repeat(MAX_SSH_MESSAGES_PER_ROUND) {
            // Null means "nothing queued yet" unless the connection is gone.
            val sshMessage = ssh_message_get(session)
                ?: return if (ssh_is_connected(session) == 0) LoginStatus.Failed
                          else LoginStatus.Pending
            handle(sshMessage)
            ssh_message_free(sshMessage)
            (phase as? Phase.Ended)?.let { return it.status }
        }
        hasMoreWork = true
        return LoginStatus.Pending
    }

    /** Closes an unfinished login. The caller removes the fd from the poller first. */
    fun close() {
        currentChannelOrNull()?.let {
            ssh_channel_close(it)
            ssh_channel_free(it)
        }
        ssh_disconnect(session)
        ssh_free(session)
    }

    private fun currentChannelOrNull(): ssh_channel? = when (val current = phase) {
        is Phase.Shell -> current.channel
        is Phase.Ended -> current.channel
        Phase.KeyExchange, is Phase.Auth, is Phase.ChannelOpen -> null
    }

    private fun end(status: LoginStatus) {
        phase = Phase.Ended(status, currentChannelOrNull())
    }

    private fun handle(sshMessage: ssh_message) {
        when (val current = phase) {
            is Phase.Auth -> handleAuth(sshMessage, current)
            is Phase.ChannelOpen -> handleChannelOpen(sshMessage, current)
            is Phase.Shell -> handleShell(sshMessage, current)
            Phase.KeyExchange, is Phase.Ended -> ssh_message_reply_default(sshMessage)
        }
    }

    private fun handleAuth(sshMessage: ssh_message, auth: Phase.Auth) {
        if (ssh_message_type(sshMessage).toUInt() != SSH_REQUEST_AUTH ||
            ssh_message_subtype(sshMessage) != SSH_AUTH_METHOD_PUBLICKEY.toInt()) {
            ssh_message_reply_default(sshMessage)
            return
        }
        if (auth.requests >= MAX_AUTH_REQUESTS) {
            end(LoginStatus.Dropped(DropReason.TOO_MANY_AUTH_REQUESTS))
            return
        }
        phase = auth.copy(requests = auth.requests + 1)
        when (ssh_message_auth_publickey_state(sshMessage)) {
            SSH_PUBLICKEY_STATE_NONE ->
                ssh_message_auth_reply_pk_ok_simple(sshMessage) // probe → ask for signature
            SSH_PUBLICKEY_STATE_VALID -> {
                val username = ssh_message_auth_user(sshMessage)?.toKString()
                val fingerprint = ssh_message_auth_pubkey(sshMessage)?.let(::fingerprintOrNull) // signature already verified
                if (username == null || fingerprint == null) {
                    end(LoginStatus.Failed)
                    return
                }
                ssh_message_auth_reply_success(sshMessage, 0)
                logQueue.enqueue("${wallClockNow()};Connect;${toLogField(cleanNick(username, fingerprint))};$fingerprint")
                phase = Phase.ChannelOpen(username, fingerprint)
            }
            else -> ssh_message_reply_default(sshMessage)
        }
    }

    private fun handleChannelOpen(sshMessage: ssh_message, open: Phase.ChannelOpen) {
        if (ssh_message_type(sshMessage) != SSH_REQUEST_CHANNEL_OPEN.toInt() ||
            ssh_message_subtype(sshMessage) != SSH_CHANNEL_SESSION.toInt()) {
            ssh_message_reply_default(sshMessage)
            return
        }
        val channel = ssh_message_channel_request_open_reply_accept(sshMessage)
        if (channel == null) end(LoginStatus.Failed)
        else phase = Phase.Shell(open.username, open.fingerprint, channel)
    }

    // Accepts only the shell: a refused pty keeps the client's terminal in line mode, so the server
    // gets whole lines instead of being woken for every key.
    private fun handleShell(sshMessage: ssh_message, shell: Phase.Shell) {
        if (ssh_message_type(sshMessage) == SSH_REQUEST_CHANNEL.toInt() &&
            ssh_message_subtype(sshMessage) == SSH_CHANNEL_REQUEST_SHELL.toInt()) {
            ssh_message_channel_request_reply_success(sshMessage)
            finishLogin(shell)
        } else ssh_message_reply_default(sshMessage)
    }

    // The login rules: everything is known by now, and there's a channel to tell the client on.
    private fun finishLogin(shell: Phase.Shell) {
        if (isValidName(shell.username)) {
            val nick = cleanNick(shell.username, shell.fingerprint)
            end(LoginStatus.Ready(shell.channel, nick, shell.fingerprint))
        } else dropForRule(shell.channel, DropReason.INVALID_NAME)
    }

    private fun dropForRule(channel: ssh_channel, reason: DropReason) {
        val bytes = "${reason.userMessage}$CRLF".encodeToByteArray()
        bytes.usePinned { ssh_channel_write(channel, it.addressOf(0), bytes.size.convert()) }
        ssh_channel_request_send_exit_status(channel, EXIT_STATUS_REFUSED)
        end(LoginStatus.Dropped(reason))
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
}
