@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import kotlin.concurrent.AtomicInt
import platform.posix.SIGINT
import platform.posix.SIGTERM
import platform.posix.sigaction
import platform.posix.sigaction as posixSigaction

// Turns the kernel's SIGINT/SIGTERM into one thing: a shutdown flag + a wake.
// The handler must be async-signal-safe, so it does nothing but set the flag and
// poke the self-pipe — the reactor does the real work on a clean point.
object Signals {
    private val flag = AtomicInt(0)

    val shutdownRequested: Boolean get() = flag.value == 1

    fun install() {
        memScoped {
            val sa = alloc<sigaction>()
            sa.__sigaction_handler.sa_handler = onSignal
            posixSigaction(SIGINT, sa.ptr, null)
            posixSigaction(SIGTERM, sa.ptr, null)
        }
    }

    // async-signal-safe: only a flag + a self-pipe poke, nothing else
    private val onSignal = staticCFunction { _: Int ->
        flag.value = 1
        SelfPipe.wake()
    }
}