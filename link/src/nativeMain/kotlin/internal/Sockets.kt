@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.link.internal

import io.github.dandidev.sshc.link.NodeAddress
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.EAGAIN
import platform.posix.EINPROGRESS
import platform.posix.EINTR
import platform.posix.EWOULDBLOCK
import platform.posix.IPPROTO_TCP
import platform.posix.MSG_NOSIGNAL
import platform.posix.SOCK_CLOEXEC
import platform.posix.SOCK_NONBLOCK
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SOMAXCONN
import platform.posix.SO_ERROR
import platform.posix.SO_REUSEADDR
import platform.posix.TCP_NODELAY
import platform.posix.accept
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.FD_CLOEXEC
import platform.posix.F_SETFD
import platform.posix.O_NONBLOCK
import platform.posix.fcntl
import platform.posix.bind
import platform.posix.close
import platform.posix.connect
import platform.posix.errno
import platform.posix.getsockopt
import platform.posix.listen
import platform.posix.posix_htons
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket

private const val READ_CHUNK_BYTES = 64 * 1024

/** What a read of a socket found. */
internal sealed interface ReadResult {
    /** [bytes] arrived. */
    class Bytes(val bytes: ByteArray) : ReadResult

    /** Nothing is there now. */
    data object Nothing : ReadResult

    /** The other end is closed, or the socket failed. */
    data object Closed : ReadResult
}

// The thin adapter over the sockets: it speaks in descriptors, never blocks, and tells errors by a result.

/** Returns a listening, non-blocking socket on [address], or null if it can't be made. */
internal fun listenOrNull(address: NodeAddress): Int? = memScoped {
    val fd = socket(AF_INET, SOCK_STREAM or SOCK_NONBLOCK or SOCK_CLOEXEC, 0)
    if (fd < 0) return@memScoped null
    val reuse = alloc<IntVar> { value = 1 }
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, reuse.ptr, sizeOf<IntVar>().convert())
    val socketAddress = socketAddressOrNull(address)
    if (socketAddress == null || bind(fd, socketAddress.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0 || listen(fd, SOMAXCONN) != 0) {
        close(fd)
        return@memScoped null
    }
    fd
}

/** Starts connecting to [address] without waiting; returns the socket, or null if it can't even start. */
internal fun startConnectingOrNull(address: NodeAddress): Int? = memScoped {
    val fd = socket(AF_INET, SOCK_STREAM or SOCK_NONBLOCK or SOCK_CLOEXEC, 0)
    if (fd < 0) return@memScoped null
    val socketAddress = socketAddressOrNull(address)
    val result = socketAddress?.let { connect(fd, it.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) }
    if (result == null || (result != 0 && errno != EINPROGRESS)) {
        close(fd)
        return@memScoped null
    }
    disableDelay(fd)
    fd
}

/** Returns a connection waiting at [listening], non-blocking, or null if none is. */
internal fun acceptOrNull(listening: Int): Int? {
    val fd = accept(listening, null, null)
    if (fd < 0) return null
    fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) or O_NONBLOCK)
    fcntl(fd, F_SETFD, FD_CLOEXEC)
    disableDelay(fd)
    return fd
}

/** Returns whether the connection started on [fd] is made, which is so once the socket has no error pending. */
internal fun isConnected(fd: Int): Boolean = memScoped {
    val error = alloc<IntVar>()
    val size = alloc<platform.posix.socklen_tVar> { value = sizeOf<IntVar>().convert() }
    getsockopt(fd, SOL_SOCKET, SO_ERROR, error.ptr, size.ptr) == 0 && error.value == 0
}

/** Reads what [fd] has now, at most a chunk. */
internal fun readFrom(fd: Int): ReadResult {
    val bytes = ByteArray(READ_CHUNK_BYTES)
    while (true) {
        val count = bytes.usePinned { recv(fd, it.addressOf(0), bytes.size.convert(), 0) }
        when {
            count > 0 -> return ReadResult.Bytes(bytes.copyOf(count.toInt()))
            count == 0L -> return ReadResult.Closed
            errno == EINTR -> continue
            errno == EAGAIN || errno == EWOULDBLOCK -> return ReadResult.Nothing
            else -> return ReadResult.Closed
        }
    }
}

/** Writes [bytes] from [from] as far as the socket takes them, and returns how many it took; -1 if the socket failed. */
internal fun writeTo(fd: Int, bytes: ByteArray, from: Int): Int {
    while (true) {
        val count = bytes.usePinned { send(fd, it.addressOf(from), (bytes.size - from).convert(), MSG_NOSIGNAL) }
        when {
            count >= 0 -> return count.toInt()
            errno == EINTR -> continue
            errno == EAGAIN || errno == EWOULDBLOCK -> return 0
            else -> return -1
        }
    }
}

/** Closes [fd]. */
internal fun closeSocket(fd: Int) {
    close(fd)
}

private fun disableDelay(fd: Int) = memScoped {
    val on = alloc<IntVar> { value = 1 }
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, on.ptr, sizeOf<IntVar>().convert())
}

private fun kotlinx.cinterop.MemScope.socketAddressOrNull(address: NodeAddress): sockaddr_in? {
    if (address.port !in 1..MAX_PORT) return null
    val result = alloc<sockaddr_in>()
    result.sin_family = AF_INET.convert()
    result.sin_port = posix_htons(address.port.convert()).convert()
    val parts = address.host.split('.').map { it.toIntOrNull() }
    if (parts.size != IPV4_PARTS || parts.any { it == null || it !in 0..BYTE_MAX }) return null
    // The address is kept in network order, which on this machine, little-endian, has the first part lowest.
    result.sin_addr.s_addr = parts.foldIndexed(0u) { i, acc, part -> acc or (checkNotNull(part).toUInt() shl (i * BITS_PER_PART)) }
    return result
}

private const val MAX_PORT = 65535
private const val IPV4_PARTS = 4
private const val BYTE_MAX = 255
private const val BITS_PER_PART = 8
