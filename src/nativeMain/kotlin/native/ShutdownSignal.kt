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
 * The pipe that carries SIGINT and SIGTERM to the reactor. The handler is in C: a Kotlin one would enter the
 * runtime on any thread, and crash one still starting. The pipe is the process's, so this is an `object`.
 */
internal object ShutdownSignal {
    private val pipeFds = IntArray(2)

    init {
        pipeFds.usePinned { if (pipe(it.addressOf(0)) != 0) error("pipe failed") }
        fcntl(pipeFds[READ_END], F_SETFL, O_NONBLOCK)
        fcntl(pipeFds[WRITE_END], F_SETFL, O_NONBLOCK)
    }

    /** The read end, readable when a shutdown is requested. */
    val fd: Int get() = pipeFds[READ_END]

    /** Starts handling SIGINT and SIGTERM; call it before the server says it's listening. */
    fun install() {
        if (install_shutdown_handler(pipeFds[WRITE_END]) != 0) error("sigaction failed")
    }

    /** Consumes a shutdown request; returns true if one arrived since the last call. */
    fun tryConsumeRequest(): Boolean = memScoped { read(fd, alloc<ByteVar>().ptr, 1u) > 0 }
}
