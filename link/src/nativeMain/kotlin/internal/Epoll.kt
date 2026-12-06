@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.link.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.linux.EPOLLERR
import platform.linux.EPOLLHUP
import platform.linux.EPOLLIN
import platform.linux.EPOLLOUT
import platform.linux.EPOLL_CTL_ADD
import platform.linux.EPOLL_CTL_DEL
import platform.linux.EPOLL_CTL_MOD
import platform.linux.epoll_create1
import platform.linux.epoll_ctl
import platform.linux.epoll_event
import platform.linux.epoll_wait
import platform.posix.close

/** What epoll found on one descriptor. */
internal class Readiness(val fd: Int, val isReadable: Boolean, val isWritable: Boolean, val hasFailed: Boolean)

/**
 * The descriptors of the link's sockets gathered under one, which is readable while any of them is ready, so that the
 * one thread that waits for the reactor can wake for all of them. Level-triggered: what isn't dealt with keeps it
 * readable.
 */
internal class Epoll {
    /** The descriptor that stands for all of them. */
    val fd: Int = epoll_create1(0).also { check(it >= 0) { "epoll_create1 failed" } }

    /** Starts watching [socket] for reading, and for writing if [forWriting]. */
    fun add(socket: Int, forWriting: Boolean = false) = control(EPOLL_CTL_ADD, socket, forWriting)

    /** Changes what [socket] is watched for. */
    fun change(socket: Int, forWriting: Boolean) = control(EPOLL_CTL_MOD, socket, forWriting)

    /** Stops watching [socket], which a close does too, but then the order matters less. */
    fun remove(socket: Int) {
        epoll_ctl(fd, EPOLL_CTL_DEL, socket, null)
    }

    /** Returns up to [MAX_EVENTS] sockets that are ready now, without waiting. */
    fun takeReady(): List<Readiness> = memScoped {
        val events = allocArray<epoll_event>(MAX_EVENTS)
        val count = epoll_wait(fd, events, MAX_EVENTS, 0)
        (0..<maxOf(count, 0)).map { i ->
            val flags = events[i].events.toInt()
            Readiness(
                fd = events[i].data.fd,
                isReadable = flags and EPOLLIN.toInt() != 0,
                isWritable = flags and EPOLLOUT.toInt() != 0,
                hasFailed = flags and (EPOLLERR.toInt() or EPOLLHUP.toInt()) != 0,
            )
        }
    }

    fun close() {
        close(fd)
    }

    private fun control(operation: Int, socket: Int, forWriting: Boolean) = memScoped {
        val event = alloc<epoll_event>()
        event.events = (EPOLLIN.toInt() or (if (forWriting) EPOLLOUT.toInt() else 0)).toUInt()
        event.data.fd = socket
        epoll_ctl(fd, operation, socket, event.ptr)
    }

    private companion object {
        const val MAX_EVENTS = 64
    }
}
