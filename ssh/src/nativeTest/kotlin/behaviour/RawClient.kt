@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import libssh.SSH_AGAIN
import libssh.SSH_AUTH_AGAIN
import libssh.SSH_AUTH_SUCCESS
import libssh.SSH_KEYTYPE_ED25519
import libssh.SSH_OK
import libssh.ssh_channel
import libssh.ssh_channel_close
import libssh.ssh_channel_get_exit_state
import libssh.ssh_channel_is_closed
import libssh.ssh_channel_is_eof
import libssh.ssh_channel_read_nonblocking
import libssh.ssh_channel_send_eof
import libssh.ssh_channel_new
import libssh.ssh_channel_request_exec
import libssh.ssh_channel_request_pty
import libssh.ssh_channel_write
import libssh.ssh_channel_open_session
import libssh.ssh_channel_request_shell
import libssh.ssh_connect
import libssh.ssh_free
import libssh.ssh_get_error
import libssh.ssh_get_fd
import libssh.ssh_key
import libssh.ssh_key_free
import libssh.ssh_keyVar
import libssh.ssh_new
import libssh.ssh_options_e
import libssh.ssh_options_set
import libssh.ssh_pki_export_privkey_to_pubkey
import libssh.ssh_pki_generate_key
import libssh.ssh_set_blocking
import libssh.ssh_userauth_list
import libssh.ssh_userauth_none
import libssh.ssh_userauth_password
import libssh.ssh_userauth_publickey
import libssh.ssh_userauth_try_publickey
import platform.posix.SHUT_RDWR
import platform.posix.SOL_SOCKET
import platform.posix.SO_LINGER
import platform.posix.linger
import platform.posix.setsockopt
import platform.posix.socklen_tVar
import platform.posix.sockaddr_in
import platform.posix.ntohs
import platform.posix.getsockname
import platform.posix.shutdown
import platform.posix.usleep
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * A libssh client for the behaviour tests that logs in step by step and then ends its connection in the way a test
 * asks: a reset, or a vanishing without a goodbye. It never blocks, so one test thread can take turns with the
 * server's session: each [step] does what can be done now. It owns its session, its channel and its key. It logs in
 * with a signed request at once, or with [probesKeyFirst] asks first whether the key would do, as OpenSSH does. It logs
 * in as [user], bytes that need not be UTF-8. Test thread only.
 */
internal class RawClient(port: Int, private val probesKeyFirst: Boolean = false, user: ByteArray = USER.encodeToByteArray()) {
    private enum class Stage { CONNECTING, AUTHENTICATING, OPENING_CHANNEL, REQUESTING_SHELL, LOGGED_IN }

    private val session = ssh_new() ?: error("ssh_new failed")
    private val key: ssh_key = memScoped {
        val generated = alloc<ssh_keyVar>()
        check(ssh_pki_generate_key(SSH_KEYTYPE_ED25519, null, generated.ptr) == SSH_OK) { "key generation failed" }
        generated.value!!
    }
    /** The public part of the key this client logs in with; the client owns it. */
    val publicKey: ssh_key = memScoped {
        val exported = alloc<ssh_keyVar>()
        check(ssh_pki_export_privkey_to_pubkey(key, exported.ptr) == SSH_OK) { "public key export failed" }
        exported.value!!
    }
    private var isKeyProbed = false
    private var channel: ssh_channel? = null
    private var stage = Stage.CONNECTING
    private var isFreed = false

    init {
        memScoped {
            ssh_options_set(session, ssh_options_e.SSH_OPTIONS_HOST, "127.0.0.1".cstr.ptr)
            ssh_options_set(session, ssh_options_e.SSH_OPTIONS_PORT, alloc<IntVar> { value = port }.ptr)
            (user + 0).usePinned { ssh_options_set(session, ssh_options_e.SSH_OPTIONS_USER, it.addressOf(0)) } // C string: bytes and a zero
        }
        ssh_set_blocking(session, 0)
    }

    /** The user name this client logs in with. */
    companion object {
        const val USER = "tester"
        private const val READ_BYTES = 4096
        private const val ARRIVAL_WAIT_MS = 1000
        private const val ARRIVAL_PAUSE_MICROSECONDS = 5000u
    }

    /** The port this client's end of the connection has, as the server sees it. */
    val localPort: Int get() = memScoped {
        val address = alloc<sockaddr_in>()
        val length = alloc<socklen_tVar> { value = sizeOf<sockaddr_in>().convert() }
        check(getsockname(ssh_get_fd(session), address.ptr.reinterpret(), length.ptr) == 0) { "getsockname failed" }
        ntohs(address.sin_port).toInt()
    }

    /** Whether the login is done, with the shell open. */
    val isLoggedIn: Boolean get() = stage == Stage.LOGGED_IN

    /** Does the next part of the login if the server has answered the one before; returns [isLoggedIn]. */
    fun step(): Boolean {
        when (stage) {
            Stage.CONNECTING -> stepConnecting()
            Stage.AUTHENTICATING -> if (probesKeyFirst && !isKeyProbed) probeKey() else {
                val result = ssh_userauth_publickey(session, null, key)
                check(result == SSH_AUTH_SUCCESS.toInt() || result == SSH_AUTH_AGAIN.toInt()) { "authentication failed: ${errorText()}" }
                if (result == SSH_AUTH_SUCCESS.toInt()) stage = Stage.OPENING_CHANNEL
            }
            Stage.OPENING_CHANNEL -> {
                val opening = channel ?: (ssh_channel_new(session) ?: error("ssh_channel_new failed")).also { channel = it }
                val result = ssh_channel_open_session(opening)
                check(result == SSH_OK || result == SSH_AGAIN) { "channel open failed: ${errorText()}" }
                if (result == SSH_OK) stage = Stage.REQUESTING_SHELL
            }
            Stage.REQUESTING_SHELL -> {
                val result = ssh_channel_request_shell(checkNotNull(channel))
                check(result == SSH_OK || result == SSH_AGAIN) { "shell request failed: ${errorText()}" }
                if (result == SSH_OK) stage = Stage.LOGGED_IN
            }
            Stage.LOGGED_IN -> {}
        }
        return isLoggedIn
    }

    private fun probeKey() {
        val result = ssh_userauth_try_publickey(session, null, publicKey)
        check(result == SSH_AUTH_SUCCESS.toInt() || result == SSH_AUTH_AGAIN.toInt()) { "the key probe failed: ${errorText()}" }
        if (result == SSH_AUTH_SUCCESS.toInt()) isKeyProbed = true
    }

    /** Does the connecting part of the login only, the SSH handshake with the server; returns whether it is done. */
    fun stepConnecting(): Boolean {
        if (stage == Stage.CONNECTING) {
            val result = ssh_connect(session)
            check(result == SSH_OK || result == SSH_AGAIN) { "connect failed: ${errorText()}" }
            if (result == SSH_OK) stage = Stage.AUTHENTICATING
        }
        return stage != Stage.CONNECTING
    }

    /**
     * Asks the server with `ssh_userauth_none` which authentication methods it offers; returns null while the answer is
     * awaited, and the methods as libssh's bit mask once it has come. Only after [stepConnecting] is done.
     */
    fun offeredAuthMethodsOrNull(): Int? {
        if (ssh_userauth_none(session, null) == SSH_AUTH_AGAIN.toInt()) return null
        return ssh_userauth_list(session, null)
    }

    /**
     * Tries to authenticate with a password; returns null while the answer is awaited, and libssh's result once it has
     * come. Only after [stepConnecting] is done.
     */
    fun tryPasswordOrNull(): Int? {
        val result = ssh_userauth_password(session, null, "not-a-real-password")
        return if (result == SSH_AUTH_AGAIN.toInt()) null else result
    }

    /**
     * Asks to run a command on the shell channel, as `ssh host command` does; returns null while the answer is awaited,
     * and libssh's result once it is known. Only after the login.
     */
    fun askForExecOrNull(): Int? {
        val result = ssh_channel_request_exec(checkNotNull(channel), "id")
        return if (result == SSH_AGAIN) null else result
    }

    /**
     * Asks for a pty on the shell channel, as OpenSSH does without `-T`; returns null while the answer is awaited, and
     * libssh's result once it is known, which is `SSH_OK` if the server agreed. Only after the login.
     */
    fun askForPtyOrNull(): Int? {
        val result = ssh_channel_request_pty(checkNotNull(channel))
        return if (result == SSH_AGAIN) null else result
    }

    /** Sends the end of its input on the shell channel, as Ctrl-D does. */
    fun sendEof() {
        ssh_channel_send_eof(checkNotNull(channel))
    }

    /** Closes its side of the shell channel. */
    fun closeChannel() {
        ssh_channel_close(checkNotNull(channel))
    }

    /** Reads what the server has written to the shell channel and has arrived, without waiting; the array is empty if nothing has. */
    fun readServerBytes(): ByteArray {
        val buffer = ByteArray(READ_BYTES)
        val count = buffer.usePinned { ssh_channel_read_nonblocking(checkNotNull(channel), it.addressOf(0), buffer.size.convert(), 0) }
        return if (count > 0) buffer.copyOf(count) else ByteArray(0)
    }

    /** Whether the server has ended its output on the shell channel, waiting up to [waitMs] milliseconds for what says so to arrive. */
    fun hasServerEnded(waitMs: Int = ARRIVAL_WAIT_MS): Boolean = awaitTrue(waitMs) { ssh_channel_is_eof(checkNotNull(channel)) != 0 }

    /** Whether the shell channel is closed from the server's side, waiting up to [waitMs] milliseconds for what says so to arrive. */
    fun isChannelClosed(waitMs: Int = ARRIVAL_WAIT_MS): Boolean = awaitTrue(waitMs) { ssh_channel_is_closed(checkNotNull(channel)) != 0 }

    /** Returns the exit status the server has sent on the shell channel, or null if none arrives within [waitMs] milliseconds. */
    fun exitStatusOrNull(waitMs: Int = ARRIVAL_WAIT_MS): Int? = memScoped {
        val status = alloc<UIntVar>()
        val arrived = awaitTrue(waitMs) { ssh_channel_get_exit_state(checkNotNull(channel), status.ptr, null, null) == SSH_OK }
        if (arrived) status.value.toInt() else null
    }

    // Reads without waiting, which also lets libssh take in the packets that have arrived, until [check] holds or the time is up.
    private fun awaitTrue(waitMs: Int, check: () -> Boolean): Boolean {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            readServerBytes()
            if (check()) return true
            if (start.elapsedNow() >= waitMs.milliseconds) return false
            usleep(ARRIVAL_PAUSE_MICROSECONDS)
        }
    }

    /** The socket of the connection, for a test that looks at it with the kernel's calls. */
    val fd: Int get() = ssh_get_fd(session)

    /** Sends [text] on the open shell channel. */
    fun send(text: String) {
        val bytes = text.encodeToByteArray()
        bytes.usePinned { ssh_channel_write(checkNotNull(channel), it.addressOf(0), bytes.size.convert()) }
    }

    /** Ends the connection with a reset instead of a normal close, as a crashed or reset peer does. */
    fun reset() {
        memScoped {
            val noLinger = alloc<linger> {
                l_onoff = 1
                l_linger = 0
            }
            setsockopt(ssh_get_fd(session), SOL_SOCKET, SO_LINGER, noLinger.ptr, sizeOf<linger>().convert())
        }
        close()
    }

    /** Drops the connection without any goodbye, the way a lost network does: the socket is shut down, not closed. */
    fun vanish() {
        shutdown(ssh_get_fd(session), SHUT_RDWR)
    }

    /** Frees the session and the key, which closes the socket; calling it again does nothing. */
    fun close() {
        if (isFreed) return
        isFreed = true
        ssh_free(session)
        ssh_key_free(key)
        ssh_key_free(publicKey)
    }

    private fun errorText(): String? = ssh_get_error(session)?.toKString()
}
