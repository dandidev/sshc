@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.AF_UNIX
import platform.posix.POLLIN
import platform.posix.SOCK_STREAM
import platform.posix.close
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.read
import platform.posix.socketpair
import platform.posix.write
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned

/** A callback for a socket that only has to keep an event from being empty. */
internal val ignoreReadable = staticCFunction { _: Int, _: Int, _: COpaquePointer? -> 0 }

/**
 * Two connected sockets for the behaviour tests of the `ssh_event_*` functions on a plain file descriptor: [watched]
 * is the one a test gives the event, and [makeReadable] puts a byte there. Owns both. Test thread only.
 */
internal class SocketPair {
    /** The end the event watches. */
    val watched: Int

    private val other: Int

    init {
        val ends = memScoped {
            val fds = allocArray<IntVar>(2)
            check(socketpair(AF_UNIX, SOCK_STREAM, 0, fds) == 0) { "socketpair failed" }
            fds[0] to fds[1]
        }
        watched = ends.first
        other = ends.second
    }

    /** Makes [watched] readable by writing one byte to the other end. */
    fun makeReadable() {
        byteArrayOf(1).usePinned { write(other, it.addressOf(0), 1.convert()) }
    }

    /** Whether [watched] has bytes to read now. */
    fun hasBytes(): Boolean = memScoped {
        val waiting = alloc<pollfd>()
        waiting.fd = watched
        waiting.events = POLLIN.toShort()
        poll(waiting.ptr, 1u, 0) > 0
    }

    /** Reads what is waiting on [watched], so that it is no longer readable. */
    fun drain() {
        ByteArray(DRAIN_BYTES).usePinned { read(watched, it.addressOf(0), DRAIN_BYTES.convert()) }
    }

    /** Closes both ends. */
    fun close() {
        close(watched)
        close(other)
    }

    private companion object {
        const val DRAIN_BYTES = 64
    }
}

/** Runs [test] with a [SocketPair], and closes it after. */
internal inline fun withSocketPair(test: (SocketPair) -> Unit) {
    val pair = SocketPair()
    try {
        test(pair)
    } finally {
        pair.close()
    }
}
