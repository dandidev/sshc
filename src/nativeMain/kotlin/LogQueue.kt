package io.github.dandidev.sshc

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

private const val QUEUE_CAPACITY = 1024
private const val LOG_FIELD_SEPARATOR = ';'
private const val LOG_SEPARATOR_REPLACEMENT = '_'

/** Replaces ";" in [value], as log fields are ";"-separated and a nick may contain it. */
internal fun toLogField(value: String): String = value.replace(LOG_FIELD_SEPARATOR, LOG_SEPARATOR_REPLACEMENT)

/**
 * The bounded queue of log lines waiting for the log thread, as stdout can block and the reactor must not. When
 * full, the oldest lines go.
 */
class LogQueue(private val output: (String) -> Unit = ::println) {
    private val lines = Channel<String>(QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Enqueues [line] without control characters, as lines can quote what a client sent. */
    fun enqueue(line: String) {
        lines.trySend(line.filter(::isDisplayable))
    }

    /** Writes the lines to the output until [close]; runs on the log thread. */
    suspend fun drain() {
        for (line in lines) output(line)
    }

    /** Ends [drain] once the queued lines are written. */
    fun close() {
        lines.close()
    }
}
