@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.link

import io.github.dandidev.sshc.link.internal.FrameReader
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.POLLIN
import platform.posix.SOCK_STREAM
import platform.posix.bind
import platform.posix.close
import platform.posix.connect
import platform.posix.getsockname
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.posix_htons
import platform.posix.recv
import platform.posix.send
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import kotlin.time.Duration

private const val LOOPBACK_LITTLE_ENDIAN = 0x0100007Fu

/** Returns a loopback port that nothing listens on now. */
internal fun freePort(): Int = memScoped {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    val address = alloc<sockaddr_in> {
        sin_family = AF_INET.convert()
        sin_addr.s_addr = LOOPBACK_LITTLE_ENDIAN
        sin_port = 0u
    }
    check(bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "bind failed" }
    val size = alloc<socklen_tVar> { value = sizeOf<sockaddr_in>().convert() }
    check(getsockname(fd, address.ptr.reinterpret(), size.ptr) == 0) { "getsockname failed" }
    close(fd)
    posix_htons(address.sin_port.convert()).toInt() and 0xFFFF
}

/** Waits until one of [fds] is readable, for at most [timeout]; returns whether one is. */
internal fun waitReadable(fds: List<Int>, timeout: Duration): Boolean = memScoped {
    val set = allocArray<pollfd>(fds.size)
    fds.forEachIndexed { i, fd ->
        set[i].fd = fd
        set[i].events = POLLIN.convert()
    }
    poll(set, fds.size.convert(), timeout.inWholeMilliseconds.toInt()) > 0
}

/** A plain TCP client on loopback that plays another node by hand, to send what a link must stand. Test thread only. */
internal class RawNode(port: Int) {
    private val fd = socket(AF_INET, SOCK_STREAM, 0).also { fd ->
        memScoped {
            val address = alloc<sockaddr_in> {
                sin_family = AF_INET.convert()
                sin_addr.s_addr = LOOPBACK_LITTLE_ENDIAN
                sin_port = posix_htons(port.convert()).convert()
            }
            check(connect(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "connect failed" }
        }
    }

    /** Sends [bytes] in one write. */
    fun send(bytes: ByteArray) {
        bytes.usePinned { check(send(fd, it.addressOf(0), bytes.size.convert(), 0) == bytes.size.convert<Long>()) { "send failed" } }
    }

    /** The packets that have arrived, cut. */
    val frames = mutableListOf<ByteArray>()

    /** Whether the other end has closed the connection. */
    var isClosed = false
        private set

    private val reader = FrameReader()

    /** Reads what has arrived, without waiting. */
    fun pump() {
        val buffer = ByteArray(65536)
        while (!isClosed && waitReadable(listOf(fd), Duration.ZERO)) {
            val count = buffer.usePinned { recv(fd, it.addressOf(0), buffer.size.convert(), 0) }
            if (count <= 0L) isClosed = true else frames += reader.feed(buffer.copyOf(count.toInt()))
        }
    }

    fun close() {
        close(fd)
    }
}
