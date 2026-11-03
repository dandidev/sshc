package io.github.dandidev.sshc

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

private const val QUEUE_CAPACITY = 1024

/**
 * The server's log, written to stdout by its own thread.
 *
 * It exists because writing to stdout can block (full pipe, paused terminal), and the reactor must
 * never wait on that. Lines go through a bounded queue; if stdout stalls, the oldest are dropped.
 */
internal class Log(private val output: (String) -> Unit = ::println) {
    private val lines = Channel<String>(QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Lines can quote what a client sent (libssh errors do), so control chars are removed centrally. */
    fun write(line: String) {
        lines.trySend(line.filter(::isDisplayable))
    }

    /** Writes lines until [close] is called. Runs on the log thread. */
    suspend fun run() {
        for (line in lines) output(line)
    }

    /** Ends [run] once the queued lines are written. */
    fun close() {
        lines.close()
    }
}
