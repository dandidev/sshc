@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.native

import kotlinx.cinterop.*
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.fcntl
import platform.posix.pipe
import platform.posix.read
import shutdownsignal.install_shutdown_handler

private const val READ_END = 0
private const val WRITE_END = 1

/**
 * Carries a shutdown request from SIGINT/SIGTERM to the reactor.
 *
 * A signal can interrupt any thread at any point, so the handler only writes a byte into a pipe,
 * whose read end is in the reactor's poll. The handler is in C (`shutdownsignal.def`): a Kotlin one enters
 * the runtime on whichever thread the kernel picks, and on a thread that is still starting that crashes
 * the server. It's an `object` because the pipe belongs to the process, and it stays open as long as the
 * process, since a signal can arrive at any moment.
 */
internal object ShutdownSignal {
    private val pipeFds = IntArray(2)

    init {
        pipeFds.usePinned { if (pipe(it.addressOf(0)) != 0) error("pipe failed") }
        fcntl(pipeFds[READ_END], F_SETFL, O_NONBLOCK)
        fcntl(pipeFds[WRITE_END], F_SETFL, O_NONBLOCK)
    }

    /** Becomes readable when a shutdown is requested, for the reactor to poll. */
    val fd: Int get() = pipeFds[READ_END]

    /** Starts handling SIGINT and SIGTERM. */
    fun install() {
        if (install_shutdown_handler(pipeFds[WRITE_END]) != 0) error("sigaction failed")
    }

    /** Whether a signal has arrived since the last call. */
    fun tryConsumeRequest(): Boolean = memScoped { read(fd, alloc<ByteVar>().ptr, 1u) > 0 }
}
