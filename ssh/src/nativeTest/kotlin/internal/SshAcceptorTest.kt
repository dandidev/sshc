@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.MemScope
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
import libssh.ssh_keyVar
import libssh.ssh_pki_export_privkey_file
import libssh.ssh_pki_generate_key
import platform.posix.AF_INET
import platform.posix.IPPROTO_TCP
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_KEEPALIVE
import platform.posix.TCP_KEEPCNT
import platform.posix.TCP_KEEPIDLE
import platform.posix.TCP_KEEPINTVL
import platform.posix.TCP_USER_TIMEOUT
import platform.posix.bind
import platform.posix.close
import platform.posix.connect
import platform.posix.getsockname
import platform.posix.getsockopt
import platform.posix.mkdtemp
import platform.posix.posix_htons
import platform.posix.rmdir
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.unlink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.fail

private const val LOOPBACK_LITTLE_ENDIAN = 0x0100007Fu // 127.0.0.1

/**
 * What the kernel says of a connection that [SshAcceptor] has accepted, over a real listening socket and a real
 * libssh session, no handshake needed: that the options which let it notice a vanished peer are set, and to what.
 * The values are those of `docs/parameters.md`, pinned here.
 */
class SshAcceptorTest {
    @Test
    fun `an accepted connection has keepalive on`() = withAcceptedConnection { fd ->
        assertNotEquals(0, optionOf(fd, SOL_SOCKET, SO_KEEPALIVE))
    }

    @Test
    fun `the first check of an idle peer comes after 60 seconds`() = withAcceptedConnection { fd ->
        assertEquals(60, optionOf(fd, IPPROTO_TCP, TCP_KEEPIDLE))
    }

    @Test
    fun `the checks come every 10 seconds`() = withAcceptedConnection { fd ->
        assertEquals(10, optionOf(fd, IPPROTO_TCP, TCP_KEEPINTVL))
    }

    @Test
    fun `three unanswered checks fail the connection`() = withAcceptedConnection { fd ->
        assertEquals(3, optionOf(fd, IPPROTO_TCP, TCP_KEEPCNT))
    }

    @Test
    fun `data left unacknowledged for 90 seconds fails the connection`() = withAcceptedConnection { fd ->
        assertEquals(90_000, optionOf(fd, IPPROTO_TCP, TCP_USER_TIMEOUT))
    }

    // Runs [test] with the socket of a connection that a listener has accepted, and cleans everything up.
    private fun withAcceptedConnection(test: (fd: Int) -> Unit) {
        val directory = memScoped { mkdtemp("/tmp/sshc-listener-test-XXXXXX".cstr.ptr)?.toKString() } ?: error("mkdtemp failed")
        val hostKey = "$directory/hostkey"
        writeHostKey(hostKey)
        val port = freePort()
        val poller = Poller()
        val listener = SshAcceptor(port.toString(), hostKey, poller, onError = { fail(it) })
        var client = -1
        var session: LibSshSession? = null
        try {
            check(listener.tryStartListening()) { "the test listener could not listen" }
            client = connectTo(port)
            session = assertNotNull(listener.acceptSessionOrNull() as? LibSshSession, "the connection was not accepted")
            test(session.fd)
        } finally {
            session?.close()
            if (client >= 0) close(client)
            listener.close()
            unlink(hostKey)
            rmdir(directory)
        }
    }

    private fun optionOf(fd: Int, level: Int, option: Int): Int = memScoped {
        val value = alloc<IntVar>()
        val size = alloc<socklen_tVar>().apply { this.value = sizeOf<IntVar>().convert() }
        check(getsockopt(fd, level, option, value.ptr, size.ptr) == 0) { "getsockopt failed" }
        value.value
    }

    private fun writeHostKey(path: String) = memScoped {
        val key = alloc<ssh_keyVar>()
        check(ssh_pki_generate_key(SSH_KEYTYPE_ED25519, null, key.ptr) == SSH_OK) { "key generation failed" }
        check(ssh_pki_export_privkey_file(key.value, null, null, null, path) == SSH_OK) { "key export failed" }
    }

    // A port that was free a moment ago: bound to 0, the kernel picks one.
    private fun freePort(): Int = memScoped {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        val address = loopback(0)
        check(bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "bind failed" }
        val size = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
        check(getsockname(fd, address.ptr.reinterpret(), size.ptr) == 0) { "getsockname failed" }
        close(fd)
        posix_htons(address.sin_port.convert()).toInt() and 0xFFFF // swapping the two bytes is its own inverse
    }

    private fun connectTo(port: Int): Int = memScoped {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        check(connect(fd, loopback(port).ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "connect failed" }
        fd
    }

    private fun MemScope.loopback(port: Int): sockaddr_in = alloc {
        sin_family = AF_INET.convert()
        sin_addr.s_addr = LOOPBACK_LITTLE_ENDIAN
        sin_port = posix_htons(port.convert()).convert()
    }
}
