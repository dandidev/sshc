@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import libssh.*
import platform.posix.EAGAIN
import platform.posix.EINTR
import platform.posix.POLLIN
import platform.posix.SHUT_RDWR
import platform.posix.SOL_SOCKET
import platform.posix.SO_LINGER
import platform.posix.errno
import platform.posix.linger
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.read
import platform.posix.setsockopt
import platform.posix.shutdown
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val HOST = "127.0.0.1"
private const val READ_BUFFER_BYTES = 4096
private const val READ_WAIT_MS = 100
private const val CONNECT_TIMEOUT_SECONDS = 5L
private const val FLOOD_FLUSH_TIMEOUT_MS = 60_000
private val DEFAULT_TIMEOUT = 5.seconds

/**
 * A real SSH client, built on libssh, for functional tests.
 *
 * Tests need clients that do what OpenSSH won't: send hostile usernames, stop reading, or vanish
 * without a goodbye. It still checks the server against [hostKey], as any client should.
 */
class TestClient(
    port: Int,
    private val user: String,
    source: String,
    private val key: ssh_key,
    hostKey: ssh_key,
    existingSocket: Int? = null,
) {
    private val session = ssh_new() ?: error("ssh_new failed")
    private lateinit var channel: ssh_channel
    private val received = StringBuilder()
    private var isClosed = false

    init {
        memScoped {
            ssh_options_set(session, ssh_options_e.SSH_OPTIONS_HOST, HOST.cstr.ptr)
            ssh_options_set(session, ssh_options_e.SSH_OPTIONS_PORT, alloc<IntVar> { value = port }.ptr)
            ssh_options_set(session, ssh_options_e.SSH_OPTIONS_USER, user.cstr.ptr)
            if (existingSocket == null) {
                ssh_options_set(session, ssh_options_e.SSH_OPTIONS_BINDADDR, source.cstr.ptr)
            } else {
                ssh_options_set(session, ssh_options_e.SSH_OPTIONS_FD, alloc<IntVar> { value = existingSocket }.ptr)
            }
            ssh_options_set(
                session,
                ssh_options_e.SSH_OPTIONS_TIMEOUT,
                alloc<LongVar> { value = CONNECT_TIMEOUT_SECONDS }.ptr,
            )
        }
        check(ssh_connect(session) == SSH_OK) { "connect failed: ${ssh_get_error(session)?.toKString()}" }
        checkHostKey(hostKey)
    }

    /** This client's `ip:port`, as the server logs it. */
    val address: String = localAddressOf(ssh_get_fd(session))

    /** Finishes a login that was left at the point right after the key exchange. */
    fun login() {
        authenticate()
        openChannel()
        requestShell()
    }

    /** Like [login], but first asks for a pty, as OpenSSH does without `-T`, and checks that it's refused. */
    fun loginAskingForPty() {
        authenticate()
        openChannel()
        check(ssh_channel_request_pty(channel) != SSH_OK) { "the server gave a pty" }
        requestShell()
    }

    fun authenticate() {
        check(ssh_userauth_publickey(session, null, key) == SSH_AUTH_SUCCESS.toInt()) { "authentication failed" }
    }

    fun openChannel() {
        channel = ssh_channel_new(session) ?: error("ssh_channel_new failed")
        check(ssh_channel_open_session(channel) == SSH_OK) { "channel open failed" }
    }

    fun requestShell() {
        check(ssh_channel_request_shell(channel) == SSH_OK) { "shell request failed" }
    }

    /** Tries to log in with [password]. Returns whether the server accepted it. */
    fun tryPassword(password: String): Boolean =
        ssh_userauth_password(session, null, password) == SSH_AUTH_SUCCESS.toInt()

    /** Asks the server to run [command] on the open channel. Returns whether the server accepted it. */
    fun tryExec(command: String): Boolean = ssh_channel_request_exec(channel, command) == SSH_OK

    fun send(text: String) = sendBytes(text.encodeToByteArray())

    fun sendBytes(bytes: ByteArray) {
        bytes.usePinned { ssh_channel_write(channel, it.addressOf(0), bytes.size.convert()) }
    }

    /** The socket of this connection, for a caller that waits on many clients at once. */
    val socketFd: Int get() = ssh_get_fd(session)

    /** What has arrived by now, without waiting: an empty array if nothing has, and null once the connection has ended. */
    fun takeAvailableOrNull(): ByteArray? {
        val buffer = ByteArray(READ_BUFFER_BYTES)
        val count = buffer.usePinned {
            ssh_channel_read_nonblocking(channel, it.addressOf(0), READ_BUFFER_BYTES.convert(), 0)
        }
        return when {
            count > 0 -> buffer.copyOf(count)
            count == 0 && ssh_channel_is_eof(channel) == 0 -> ByteArray(0)
            else -> null
        }
    }

    /** Waits for [text] and returns what arrived up to and including it; later output stays for the next wait. */
    fun await(text: String, timeout: Duration = DEFAULT_TIMEOUT): String {
        readUntil(timeout, text) { text in received }
        val end = received.indexOf(text) + text.length
        return received.substring(0, end).also { received.deleteRange(0, end) }
    }

    /** Waits until every one of [texts] has arrived, and returns everything received. */
    fun awaitAll(texts: List<String>, timeout: Duration = DEFAULT_TIMEOUT): String {
        readUntil(timeout, "all of ${texts.size} texts") { texts.all { it in received } }
        return received.toString().also { received.clear() }
    }

    /** Waits until [text] has arrived [times] times in all, then forgets what arrived. */
    fun awaitCount(text: String, times: Int, timeout: Duration) {
        val start = TimeSource.Monotonic.markNow()
        val buffer = ByteArray(READ_BUFFER_BYTES)
        var seen = 0
        while (seen < times) {
            if (start.elapsedNow() > timeout) fail("only $seen of $times '$text' within $timeout")
            val count = buffer.usePinned {
                ssh_channel_read_timeout(channel, it.addressOf(0), READ_BUFFER_BYTES.convert(), 0, READ_WAIT_MS)
            }
            if (count > 0) received.append(buffer.decodeToString(0, count))
            else if (count == SSH_ERROR || ssh_channel_is_eof(channel) != 0) fail("connection ended after $seen of $times '$text'")
            val lastMatchEnd = received.lastIndexOf(text).let { if (it < 0) 0 else it + text.length }
            seen += Regex.escape(text).toRegex().findAll(received.substring(0, lastMatchEnd)).count()
            received.deleteRange(0, lastMatchEnd)
        }
        received.clear()
    }

    /**
     * Sends [count] channel open requests without waiting for an answer, which no ordinary client does.
     * It forgets each channel right away, so that only the server is left holding anything.
     */
    fun floodWithChannelOpens(count: Int) {
        ssh_set_blocking(session, 0)
        repeat(count) {
            val unwanted = ssh_channel_new(session) ?: error("ssh_channel_new failed")
            ssh_channel_open_session(unwanted)
            ssh_channel_free(unwanted)
        }
        check(ssh_blocking_flush(session, FLOOD_FLUSH_TIMEOUT_MS) == SSH_OK) { "the flood was not sent" }
        ssh_set_blocking(session, 1)
    }

    /** Says it won't send anything more, as Ctrl-D does in a terminal. */
    fun endInput() {
        ssh_channel_send_eof(channel)
    }

    /** Drops the connection without any goodbye, the way a crash or a lost network does. */
    fun vanish() {
        shutdown(ssh_get_fd(session), SHUT_RDWR)
    }

    /**
     * Waits until the server closes the connection, and fails if that takes longer than [timeout]. It reads
     * the socket itself, past libssh, so this client stays silent and can't be the one to end anything.
     */
    fun awaitServerHangUp(timeout: Duration = DEFAULT_TIMEOUT) = awaitHangUp(ssh_get_fd(session), timeout)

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

    /** Frees the session, which closes the socket; calling it again does nothing. */
    fun close() {
        if (isClosed) return
        isClosed = true
        ssh_free(session)
    }

    private fun readUntil(timeout: Duration, description: String, done: () -> Boolean) {
        val start = TimeSource.Monotonic.markNow()
        val buffer = ByteArray(READ_BUFFER_BYTES)
        while (!done()) {
            if (start.elapsedNow() > timeout) fail("no $description within $timeout in: $received")
            val count = buffer.usePinned {
                ssh_channel_read_timeout(channel, it.addressOf(0), READ_BUFFER_BYTES.convert(), 0, READ_WAIT_MS)
            }
            if (count > 0) received.append(buffer.decodeToString(0, count))
            else if (count == SSH_ERROR || ssh_channel_is_eof(channel) != 0) fail("connection ended, no $description in: $received")
        }
    }

    private fun checkHostKey(expected: ssh_key) = memScoped {
        val actual = alloc<ssh_keyVar>()
        check(ssh_get_server_publickey(session, actual.ptr) == SSH_OK) { "no server key" }
        val same = ssh_key_cmp(actual.value, expected, SSH_KEY_CMP_PUBLIC) == 0
        ssh_key_free(actual.value)
        check(same) { "server key doesn't match" }
    }
}

/** Reads and discards what arrives on [fd] until the server closes it, and fails after [timeout]. */
fun awaitHangUp(fd: Int, timeout: Duration = DEFAULT_TIMEOUT) = memScoped {
    val start = TimeSource.Monotonic.markNow()
    val readable = alloc<pollfd> {
        this.fd = fd
        events = POLLIN.toShort()
    }
    val discarded = allocArray<ByteVar>(READ_BUFFER_BYTES)
    while (true) {
        if (start.elapsedNow() > timeout) fail("the server still hadn't closed the connection after $timeout")
        if (poll(readable.ptr, 1u, READ_WAIT_MS) <= 0) continue
        val count = read(fd, discarded, READ_BUFFER_BYTES.convert())
        if (count == 0L || (count < 0 && errno != EAGAIN && errno != EINTR)) break
    }
}
