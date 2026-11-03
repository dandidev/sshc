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

private const val READ_END = 0
private const val WRITE_END = 1

/**
 * Carries a shutdown request from SIGINT/SIGTERM to the reactor.
 *
 * A signal can interrupt any thread at any point, so the handler only writes a byte into a pipe,
 * whose read end is in the reactor's poll. It's an `object` because a signal handler can't be given
 * any parameters, and the pipe stays open as long as the process, since a signal can arrive at any moment.
 */
internal object ShutdownSignal {
    private val pipeFds = IntArray(2)
    private val byte = nativeHeap.alloc<ByteVar>() // allocated up front: the handler must not allocate

    init {
        pipeFds.usePinned { if (pipe(it.addressOf(0)) != 0) error("pipe failed") }
        fcntl(pipeFds[READ_END], F_SETFL, O_NONBLOCK)
        fcntl(pipeFds[WRITE_END], F_SETFL, O_NONBLOCK)
    }

    /** Becomes readable when a shutdown is requested, for the reactor to poll. */
    val fd: Int get() = pipeFds[READ_END]

    /** Starts handling SIGINT and SIGTERM. */
    fun install() {
        memScoped {
            val action = alloc<sigaction>()
            action.__sigaction_handler.sa_handler = onSignal
            posixSigaction(SIGINT, action.ptr, null)
            posixSigaction(SIGTERM, action.ptr, null)
        }
    }

    /** Whether a signal has arrived since the last call. */
    fun requested(): Boolean = memScoped { read(fd, alloc<ByteVar>().ptr, 1u) > 0 }

    /** Called by the signal handler, which is why it must not allocate. */
    internal fun notifyFromHandler() {
        write(pipeFds[WRITE_END], byte.ptr, 1u)
    }
}

private val onSignal = staticCFunction { _: Int -> ShutdownSignal.notifyFromHandler() }
