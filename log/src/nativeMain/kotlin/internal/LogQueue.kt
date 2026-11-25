package io.github.dandidev.sshc.log.internal

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

internal const val QUEUE_CAPACITY = 1024

/** The queue of the process's log. */
internal val logQueue = LogQueue()

/**
 * The lines waiting for the log thread, in a queue of at most [QUEUE_CAPACITY] whose oldest lines go when it is full,
 * so that a stalled output holds nobody up. Safe to use from any thread.
 */
internal class LogQueue {
    private val lines = Channel<String>(QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Adds [line], without waiting; after [close] it is not kept. */
    fun queue(line: String) {
        lines.trySend(line)
    }

    /** Gives the lines to [output] as they come, until [close] and the last of them. */
    suspend fun drain(output: (String) -> Unit) {
        for (line in lines) output(line)
    }

    /** Ends [drain] once the queued lines are given out. */
    fun close() {
        lines.close()
    }

    /** Takes every waiting line, oldest first. */
    fun takeQueued(): List<String> = generateSequence { lines.tryReceive().getOrNull() }.toList()
}
