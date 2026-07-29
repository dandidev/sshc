@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import libssh.SSH_AUTH_METHOD_NONE
import libssh.SSH_AUTH_METHOD_PUBLICKEY
import libssh.SSH_CHANNEL_REQUEST_PTY
import libssh.SSH_CHANNEL_REQUEST_SHELL
import libssh.SSH_CHANNEL_SESSION
import libssh.SSH_OK
import libssh.SSH_REQUEST_AUTH
import libssh.SSH_REQUEST_CHANNEL
import libssh.SSH_REQUEST_CHANNEL_OPEN
import libssh.ssh_bind_accept
import libssh.ssh_bind_listen
import libssh.ssh_bind_new
import libssh.ssh_bind_options_e
import libssh.ssh_bind_options_set
import libssh.ssh_channel
import libssh.ssh_channel_close
import libssh.ssh_channel_free
import libssh.ssh_disconnect
import libssh.ssh_free
import libssh.ssh_get_error
import libssh.ssh_handle_key_exchange
import libssh.ssh_message_auth_reply_success
import libssh.ssh_message_auth_user
import libssh.ssh_message_channel_request_open_reply_accept
import libssh.ssh_message_channel_request_reply_success
import libssh.ssh_message_free
import libssh.ssh_message_get
import libssh.ssh_message_reply_default
import libssh.ssh_message_subtype
import libssh.ssh_message_type
import libssh.ssh_new
import libssh.ssh_session
import libssh.ssh_set_auth_methods
import libssh.ssh_set_blocking

// Accepts SSH connections, runs the blocking handshake, hands ready sessions to the reactor.
class SshServer(
    private val reactor: Reactor,
    private val port: String = "2222",
    private val hostkey: String = "hostkey",
) {
    private val bind = ssh_bind_new() ?: error("ssh_bind_new failed")

    fun start() {
        memScoped {
            ssh_bind_options_set(bind, ssh_bind_options_e.SSH_BIND_OPTIONS_BINDPORT_STR, port.cstr.ptr)
            ssh_bind_options_set(bind, ssh_bind_options_e.SSH_BIND_OPTIONS_HOSTKEY, hostkey.cstr.ptr)
        }
        if (ssh_bind_listen(bind) != SSH_OK) {
            println("listen error: " + ssh_get_error(bind)?.toKString()); return
        }
        println("Listening on :$port")

        // accept loop: one blocking handshake per connection
        while (true) {
            val session = ssh_new()
            if (ssh_bind_accept(bind, session) != SSH_OK) {
                println("accept error: " + ssh_get_error(bind)?.toKString())
                ssh_free(session); continue
            }
            val conn = handshake(session) ?: continue

            // hand off to reactor: switch to non-blocking, then enqueue + wake
            ssh_set_blocking(conn.session, 0)
            reactor.submit(conn)
        }
    }

    // Blocking, linear handshake on the accept thread.
    // Returns a READY session, or null on failure (cleaning up as it goes).
    private fun handshake(session: ssh_session?): SessionState? {
        // key exchange
        if (ssh_handle_key_exchange(session) != SSH_OK) {
            println("kex error: " + ssh_get_error(session)?.toKString())
            ssh_disconnect(session); ssh_free(session); return null
        }

        ssh_set_auth_methods(session, (SSH_AUTH_METHOD_NONE or SSH_AUTH_METHOD_PUBLICKEY).toInt())

        // auth: accept the first request, take the username as the nick
        var nick: String? = null
        while (nick == null) {
            val msg = ssh_message_get(session) ?: break
            if (ssh_message_type(msg).toUInt() == SSH_REQUEST_AUTH) {
                nick = ssh_message_auth_user(msg)?.toKString()
                ssh_message_auth_reply_success(msg, 0)
            } else ssh_message_reply_default(msg)
            ssh_message_free(msg)
        }
        if (nick == null) { ssh_disconnect(session); ssh_free(session); return null }
        println(">>> Connected: $nick")

        // wait for the session channel to open
        var chan: ssh_channel? = null
        while (chan == null) {
            val msg = ssh_message_get(session) ?: break
            if (ssh_message_type(msg) == SSH_REQUEST_CHANNEL_OPEN.toInt() &&
                ssh_message_subtype(msg) == SSH_CHANNEL_SESSION.toInt()) {
                chan = ssh_message_channel_request_open_reply_accept(msg)
            } else ssh_message_reply_default(msg)
            ssh_message_free(msg)
        }
        if (chan == null) { ssh_disconnect(session); ssh_free(session); return null }

        // accept pty + shell requests; the shell request means the session is interactive
        var shellReady = false
        while (!shellReady) {
            val msg = ssh_message_get(session) ?: break
            val type = ssh_message_type(msg); val sub = ssh_message_subtype(msg)
            if (type == SSH_REQUEST_CHANNEL.toInt() &&
                (sub == SSH_CHANNEL_REQUEST_PTY.toInt() || sub == SSH_CHANNEL_REQUEST_SHELL.toInt())) {
                ssh_message_channel_request_reply_success(msg)
                if (sub == SSH_CHANNEL_REQUEST_SHELL.toInt()) shellReady = true
            } else ssh_message_reply_default(msg)
            ssh_message_free(msg)
        }
        // shell loop broke without a shell request → clean up
        if (!shellReady) {
            ssh_channel_close(chan); ssh_channel_free(chan)
            ssh_disconnect(session); ssh_free(session); return null
        }

        return SessionState(session, chan, nick)
    }
}