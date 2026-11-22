@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_AUTH_METHOD_PUBLICKEY
import libssh.SSH_PUBLICKEY_STATE_NONE
import libssh.ssh_message
import libssh.ssh_message_auth_reply_pk_ok_simple
import libssh.ssh_message_auth_reply_success
import libssh.ssh_message_auth_publickey_state
import libssh.ssh_message_channel_request_open_reply_accept
import libssh.ssh_message_free
import libssh.ssh_message_get
import libssh.ssh_message_reply_default
import libssh.ssh_session
import libssh.ssh_set_auth_methods
import platform.posix.usleep
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val REQUEST_TIMEOUT = 5.seconds
private const val TURN_PAUSE_MICROSECONDS = 1000u

/**
 * A login that a test takes one request at a time: a client that has done the handshake, and the server's session
 * with only public key offered, which answers nothing by itself. The test fetches each request the client sends with
 * `ssh_message_get` and decides the reply, so that what each `ssh_message_*` function does is measured alone. It
 * frees the session, the client and the server on [close]. Test thread only.
 */
internal class ManualLogin(probesKeyFirst: Boolean = false) {
    val server = LoopbackServer()
    val client = RawClient(server.port, probesKeyFirst)
    val session: ssh_session = server.keyExchanged(client).also { ssh_set_auth_methods(it, SSH_AUTH_METHOD_PUBLICKEY.toInt()) }

    /** Takes turns with the client until the session has a request, and returns it unanswered; fails after a few seconds. */
    fun nextRequest(): ssh_message {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            client.step()
            ssh_message_get(session)?.let { return it }
            check(start.elapsedNow() < REQUEST_TIMEOUT) { "no request came within $REQUEST_TIMEOUT" }
            usleep(TURN_PAUSE_MICROSECONDS)
        }
    }

    /**
     * Accepts the client's request for the authentication service, which libssh puts first, with
     * \`ssh_message_reply_default\`, and returns the next request, the first authentication, unanswered.
     */
    fun firstAuthRequest(): ssh_message {
        nextRequest().also { ssh_message_reply_default(it); ssh_message_free(it) }
        return nextRequest()
    }

    /** Answers the client's public key requests, the probe first if it sends one, and returns the request to open a channel, unanswered. */
    fun requestToOpenChannel(): ssh_message {
        var auth = firstAuthRequest()
        if (ssh_message_auth_publickey_state(auth) == SSH_PUBLICKEY_STATE_NONE) {
            ssh_message_auth_reply_pk_ok_simple(auth)
            ssh_message_free(auth)
            auth = nextRequest()
        }
        ssh_message_auth_reply_success(auth, 0)
        ssh_message_free(auth)
        return nextRequest()
    }

    /** Accepts the channel, and returns the client's request for a shell, unanswered. */
    fun requestForShell(): ssh_message {
        val opening = requestToOpenChannel()
        checkNotNull(ssh_message_channel_request_open_reply_accept(opening)) { "the channel was not accepted" }
        ssh_message_free(opening)
        return nextRequest()
    }

    /** Frees the session, the client and the server. */
    fun close() {
        server.freeSession(session)
        client.close()
        server.close()
    }
}

/** Runs [test] with a [ManualLogin], whose client asks about its key first if [probesKeyFirst], and closes it after. */
internal inline fun withManualLogin(probesKeyFirst: Boolean = false, test: (ManualLogin) -> Unit) {
    val login = ManualLogin(probesKeyFirst)
    try {
        test(login)
    } finally {
        login.close()
    }
}
