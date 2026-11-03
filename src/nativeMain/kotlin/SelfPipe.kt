@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.close
import platform.posix.fcntl
import platform.posix.pipe
import platform.posix.read
import platform.posix.write

// Owns an OS pipe used only to wake the reactor sleeping in ssh_event_dopoll.
// One pipe, many writers (accept on entry, a handshake with more to do, signal on shutdown);
// the read end lives in the reactor's poll set. The raw fds stay private — callers
// only see wake()/drain()/readFd/close().
object SelfPipe {
    private val fds = IntArray(2)

    init {
        fds.usePinned { if (pipe(it.addressOf(0)) != 0) error("pipe failed") }
        fcntl(fds[0], F_SETFL, O_NONBLOCK)
        fcntl(fds[1], F_SETFL, O_NONBLOCK)
    }

    // read end — handed to the reactor's ssh_event_add_fd (value, not ownership)
    val readFd: Int get() = fds[0]

    // any thread or the signal handler calls this — writes one byte to the write end
    fun wake() {
        memScoped { val b = alloc<ByteVar>().apply { value = 1 }; write(fds[1], b.ptr, 1u) }
    }

    // reactor drains the byte(s) after waking, so the pipe doesn't stay readable
    fun drain() {
        memScoped { val buf = allocArray<ByteVar>(64); while (read(fds[0], buf, 64u) > 0) {} }
    }

    // reactor's shutdown() closes it — SelfPipe owns these fds, so it frees them
    fun close() {
        close(fds[0]); close(fds[1])
    }
}