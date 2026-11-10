package io.github.dandidev.sshc

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

private const val QUEUE_CAPACITY = 1024
private const val LOG_FIELD_SEPARATOR = ';'
private const val LOG_SEPARATOR_REPLACEMENT = '_'

/** Log lines are ";"-separated, and a nick may contain that character. */
internal fun toLogField(value: String): String = value.replace(LOG_FIELD_SEPARATOR, LOG_SEPARATOR_REPLACEMENT)

/**
 * The bounded queue that log lines wait in until the log thread writes them to stdout.
 *
 * It exists because writing to stdout can block (full pipe, paused terminal), and the reactor must
 * never wait on that. If stdout stalls and the queue fills up, the oldest lines are dropped.
 */
class LogQueue(private val output: (String) -> Unit = ::println) {
    private val lines = Channel<String>(QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Lines can quote what a client sent (libssh errors do), so control chars are removed centrally. */
    fun enqueue(line: String) {
        lines.trySend(line.filter(::isDisplayable))
    }

    /** Writes lines to the output until [close] is called. Runs on the log thread. */
    suspend fun drain() {
        for (line in lines) output(line)
    }

    /** Ends [drain] once the queued lines are written. */
    fun close() {
        lines.close()
    }
}
