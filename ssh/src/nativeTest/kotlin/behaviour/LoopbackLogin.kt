@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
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
import libssh.ssh_handle_key_exchange
import libssh.ssh_message
import libssh.ssh_message_auth_publickey_state
import libssh.ssh_message_auth_reply_pk_ok_simple
import libssh.ssh_message_auth_reply_success
import libssh.ssh_message_channel_request_open_reply_accept
import libssh.ssh_message_channel_request_reply_success
import libssh.ssh_message_free
import libssh.ssh_message_get
import libssh.ssh_message_reply_default
import libssh.ssh_message_subtype
import libssh.ssh_message_type
import libssh.ssh_session
import libssh.ssh_set_auth_methods
import platform.posix.usleep
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val LOGIN_TIMEOUT = 5.seconds
private const val TURN_PAUSE_MICROSECONDS = 1000u

/** A session the server side of a login produced: the libssh session, and the channel the client's shell runs on. */
internal class LoggedInSession(val handle: ssh_session, val channel: ssh_channel)

/**
 * Logs [client] in against this server and returns the server's side of it, with the shell open: key exchange, a
 * public key login and a session channel, done with the `ssh_*` functions alone, taking turns with the client on
 * this thread because both are non-blocking. Fails if it takes longer than a few seconds.
 */
internal fun LoopbackServer.logIn(client: RawClient): LoggedInSession {
    val start = TimeSource.Monotonic.markNow()
    var login: ServerLogin? = null
    while (true) {
        client.step()
        login = login ?: acceptSessionOrNull()?.let(::ServerLogin)
        val done = login?.step()
        if (client.isLoggedIn && done != null) return done
        check(start.elapsedNow() < LOGIN_TIMEOUT) { "the login did not finish within $LOGIN_TIMEOUT" }
        usleep(TURN_PAUSE_MICROSECONDS)
    }
}

/** The server side of one login, taken a step at a time: the key exchange, then each request the client makes. */
internal class ServerLogin(private val handle: ssh_session) {
    private var isKeyExchangeDone = false
    private var channel: ssh_channel? = null
    private var isShellOpen = false

    /** Returns the logged-in session once the shell is open, or null while the login goes on. A step never waits. */
    fun step(): LoggedInSession? {
        if (!isKeyExchangeDone) {
            when (ssh_handle_key_exchange(handle)) {
                SSH_OK -> {
                    isKeyExchangeDone = true
                    ssh_set_auth_methods(handle, SSH_AUTH_METHOD_PUBLICKEY.toInt())
                }
                SSH_AGAIN -> return null
                else -> error("the key exchange failed")
            }
        }
        while (!isShellOpen) {
            val request = ssh_message_get(handle) ?: return null
            try {
                answer(request)
            } finally {
                ssh_message_free(request)
            }
        }
        return LoggedInSession(handle, checkNotNull(channel))
    }

    private fun answer(request: ssh_message) {
        val type = ssh_message_type(request)
        val subtype = ssh_message_subtype(request)
        when {
            type.toUInt() == SSH_REQUEST_AUTH && subtype == SSH_AUTH_METHOD_PUBLICKEY.toInt() ->
                when (ssh_message_auth_publickey_state(request)) {
                    SSH_PUBLICKEY_STATE_NONE -> ssh_message_auth_reply_pk_ok_simple(request)
                    SSH_PUBLICKEY_STATE_VALID -> ssh_message_auth_reply_success(request, 0)
                    else -> ssh_message_reply_default(request)
                }
            type == SSH_REQUEST_CHANNEL_OPEN.toInt() && subtype == SSH_CHANNEL_SESSION.toInt() ->
                channel = ssh_message_channel_request_open_reply_accept(request)
            type == SSH_REQUEST_CHANNEL.toInt() && subtype == SSH_CHANNEL_REQUEST_SHELL.toInt() -> {
                ssh_message_channel_request_reply_success(request)
                isShellOpen = true
            }
            else -> ssh_message_reply_default(request)
        }
    }
}
