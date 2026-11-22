@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import kotlinx.cinterop.IntVar
import platform.posix.AF_INET
import platform.posix.ECONNREFUSED
import platform.posix.EINPROGRESS
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.POLLIN
import platform.posix.POLLOUT
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_ERROR
import platform.posix.close
import platform.posix.connect
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.getsockopt
import platform.posix.poll
import platform.posix.recv
import platform.posix.write
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import platform.posix.pollfd
import platform.posix.posix_htons
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar

private const val ENDING_WAIT_MS = 1000
private const val ENDING_READ_BYTES = 512

/** Plain TCP clients on loopback for the behaviour tests of the listening functions, which look at a port without any SSH. Test thread only. */
internal object TcpProbe {
    /** Starts a connection to [port] without waiting for it, and returns the socket; the caller [close]s it. */
    fun startConnecting(port: Int): Int {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        check(fd >= 0) { "socket failed" }
        fcntl(fd, F_SETFL, O_NONBLOCK)
        val result = connectTo(fd, port)
        check(result == 0 || errno == EINPROGRESS) { "connect failed with $errno" }
        return fd
    }

    /** Whether the connection started on [fd] is complete, which for a listening port means it sits in its queue or has been accepted. */
    fun isEstablished(fd: Int): Boolean = memScoped {
        val waiting = alloc<pollfd>()
        waiting.fd = fd
        waiting.events = POLLOUT.toShort()
        if (poll(waiting.ptr, 1u, 0) <= 0) return false
        val error = alloc<IntVar>()
        val size = alloc<socklen_tVar>().apply { value = sizeOf<IntVar>().convert() }
        getsockopt(fd, SOL_SOCKET, SO_ERROR, error.ptr, size.ptr)
        error.value == 0
    }

    /** Whether a connection to [port] is refused at once, as it is when nothing listens there. */
    fun isRefused(port: Int): Boolean {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        val refused = connectTo(fd, port) != 0 && errno == ECONNREFUSED
        close(fd)
        return refused
    }

    /** Whether [fd] is in non-blocking mode. */
    fun isNonBlocking(fd: Int): Boolean = fcntl(fd, F_GETFL) and O_NONBLOCK != 0

    /** Sends [text] on [fd], a connection that is established. */
    fun send(fd: Int, text: String) {
        val bytes = text.encodeToByteArray()
        bytes.usePinned { write(fd, it.addressOf(0), bytes.size.convert()) }
    }

    /** Whether the other side has closed the connection of [fd], which shows as a read of 0 bytes after any bytes it sent; waits up to [waitMs] milliseconds for it. */
    fun hasEnded(fd: Int, waitMs: Int = ENDING_WAIT_MS): Boolean = memScoped {
        val start = TimeSource.Monotonic.markNow()
        val buffer = allocArray<ByteVar>(ENDING_READ_BYTES)
        while (start.elapsedNow() < waitMs.milliseconds) {
            val waiting = alloc<pollfd>()
            waiting.fd = fd
            waiting.events = POLLIN.toShort()
            if (poll(waiting.ptr, 1u, waitMs) <= 0) return false
            val count = recv(fd, buffer, ENDING_READ_BYTES.convert(), 0)
            if (count == 0L) return true
            if (count < 0L) return false
        }
        false
    }

    /** Whether [fd] has bytes to read now, or within [waitMs] milliseconds. */
    fun hasBytes(fd: Int, waitMs: Int = 0): Boolean = memScoped {
        val waiting = alloc<pollfd>()
        waiting.fd = fd
        waiting.events = POLLIN.toShort()
        poll(waiting.ptr, 1u, waitMs) > 0
    }

    /** Closes a socket that [startConnecting] gave. */
    fun close(fd: Int) {
        platform.posix.close(fd)
    }

    private fun connectTo(fd: Int, port: Int): Int = memScoped {
        val address = alloc<sockaddr_in> {
            sin_family = AF_INET.convert()
            sin_addr.s_addr = 0x0100007Fu // 127.0.0.1
            sin_port = posix_htons(port.toShort()).toUShort()
        }
        connect(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert())
    }
}
