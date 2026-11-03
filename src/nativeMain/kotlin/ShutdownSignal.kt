@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.SIGINT
import platform.posix.SIGTERM
import platform.posix.fcntl
import platform.posix.pipe
import platform.posix.read
import platform.posix.sigaction
import platform.posix.write
import platform.posix.sigaction as posixSigaction

// Carries a shutdown request from SIGINT/SIGTERM to the reactor: the handler writes a byte
// into a pipe, whose read end is in the reactor's poll. The pipe lives as long as the process,
// because a signal can arrive at any moment.
object ShutdownSignal {
    private val pipeFds = IntArray(2)
    private val byte = nativeHeap.alloc<ByteVar>() // allocated up front: the handler must not allocate

    init {
        pipeFds.usePinned { if (pipe(it.addressOf(0)) != 0) error("pipe failed") }
        fcntl(pipeFds[0], F_SETFL, O_NONBLOCK)
        fcntl(pipeFds[1], F_SETFL, O_NONBLOCK)
    }

    val fd: Int get() = pipeFds[0]

    fun install() {
        memScoped {
            val action = alloc<sigaction>()
            action.__sigaction_handler.sa_handler = onSignal
            posixSigaction(SIGINT, action.ptr, null)
            posixSigaction(SIGTERM, action.ptr, null)
        }
    }

    fun requested(): Boolean = memScoped { read(fd, alloc<ByteVar>().ptr, 1u) > 0 }

    internal fun notifyFromHandler() {
        write(pipeFds[1], byte.ptr, 1u)
    }
}

private val onSignal = staticCFunction { _: Int -> ShutdownSignal.notifyFromHandler() }
