@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import libssh.SSH_KEYTYPE_ED25519
import libssh.SSH_OK
import libssh.ssh_bind_accept
import libssh.ssh_bind_free
import libssh.ssh_bind_get_fd
import libssh.ssh_bind_listen
import libssh.ssh_bind_new
import libssh.ssh_bind_options_e
import libssh.ssh_bind_options_set
import libssh.ssh_free
import libssh.ssh_key_free
import libssh.ssh_keyVar
import libssh.ssh_new
import libssh.ssh_pki_export_privkey_file
import libssh.ssh_pki_generate_key
import libssh.ssh_session
import libssh.ssh_set_blocking
import platform.posix.AF_INET
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.POLLIN
import platform.posix.SOCK_STREAM
import platform.posix.bind
import platform.posix.close
import platform.posix.fcntl
import platform.posix.getsockname
import platform.posix.mkdtemp
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.posix_htons
import platform.posix.rmdir
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.unlink

private const val LOOPBACK_LITTLE_ENDIAN = 0x0100007Fu // 127.0.0.1

/**
 * A libssh server on a loopback port for the behaviour tests, made with the `ssh_bind_*` functions alone, not with
 * the program's own listener, so that what a test shows is libssh's. It owns the host key file and the bind, and
 * hands out the sessions it accepts, which the caller frees with [freeSession]. Test thread only.
 */
internal class LoopbackServer {
    private val directory = createTempDirectory()
    private val hostKeyPath = "$directory/hostkey"
    private val bind = ssh_bind_new() ?: error("ssh_bind_new failed")

    /** The port the server listens on. */
    val port: Int = freePort()

    init {
        writeHostKey(hostKeyPath)
        memScoped {
            ssh_bind_options_set(bind, ssh_bind_options_e.SSH_BIND_OPTIONS_BINDADDR, "127.0.0.1".cstr.ptr)
            ssh_bind_options_set(bind, ssh_bind_options_e.SSH_BIND_OPTIONS_BINDPORT_STR, port.toString().cstr.ptr)
            ssh_bind_options_set(bind, ssh_bind_options_e.SSH_BIND_OPTIONS_HOSTKEY, hostKeyPath.cstr.ptr)
        }
        check(ssh_bind_listen(bind) == SSH_OK) { "the loopback server could not listen" }
        fcntl(ssh_bind_get_fd(bind), F_SETFL, O_NONBLOCK) // accepting must not wait for a client that is not there
    }

    /** Returns the next waiting connection as a non-blocking session, or null if none waits. */
    fun acceptSessionOrNull(): ssh_session? {
        if (!hasPendingConnection()) return null
        val session = ssh_new() ?: error("ssh_new failed")
        check(ssh_bind_accept(bind, session) == SSH_OK) { "accept failed" }
        ssh_set_blocking(session, 0)
        return session
    }

    /** Frees a session that [acceptSessionOrNull] gave, which closes its socket. */
    fun freeSession(session: ssh_session) = ssh_free(session)

    /** Frees the bind and removes the host key. */
    fun close() {
        ssh_bind_free(bind)
        unlink(hostKeyPath)
        rmdir(directory)
    }

    private fun hasPendingConnection(): Boolean = memScoped {
        val listening = alloc<pollfd>()
        listening.fd = ssh_bind_get_fd(bind)
        listening.events = POLLIN.toShort()
        poll(listening.ptr, 1u, 0) > 0
    }
}

/** Makes an empty directory under `/tmp` for a test's files, which the test removes. */
internal fun createTempDirectory(): String =
    memScoped { mkdtemp("/tmp/sshc-behaviour-XXXXXX".cstr.ptr)?.toKString() } ?: error("mkdtemp failed")

/** Writes a fresh ed25519 host key to [path], in the file format `SSH_BIND_OPTIONS_HOSTKEY` takes. */
internal fun writeHostKey(path: String) = memScoped {
    val key = alloc<ssh_keyVar>()
    check(ssh_pki_generate_key(SSH_KEYTYPE_ED25519, null, key.ptr) == SSH_OK) { "key generation failed" }
    check(ssh_pki_export_privkey_file(key.value, null, null, null, path) == SSH_OK) { "key export failed" }
    ssh_key_free(key.value)
}

/** Returns a loopback port that was free a moment ago: bound to 0, the kernel picks one. */
internal fun freePort(): Int = memScoped {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    val address = alloc<sockaddr_in> {
        sin_family = AF_INET.convert()
        sin_addr.s_addr = LOOPBACK_LITTLE_ENDIAN
        sin_port = 0u
    }
    check(bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "bind failed" }
    val size = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
    check(getsockname(fd, address.ptr.reinterpret(), size.ptr) == 0) { "getsockname failed" }
    close(fd)
    posix_htons(address.sin_port.convert()).toInt() and 0xFFFF // swapping the two bytes is its own inverse
}
