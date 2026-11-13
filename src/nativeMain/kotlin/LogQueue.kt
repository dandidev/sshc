package io.github.dandidev.sshc

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

private const val QUEUE_CAPACITY = 1024
private const val LOG_FIELD_SEPARATOR = ';'
private const val LOG_SEPARATOR_REPLACEMENT = '_'

/** Log lines are ";"-separated, and a nick may contain that character. */
internal fun toLogField(value: String): String = value.replace(LOG_FIELD_SEPARATOR, LOG_SEPARATOR_REPLACEMENT)

/** Log lines waiting for the log thread, as stdout can block and the reactor must not; when full, the oldest go. */
class LogQueue(private val output: (String) -> Unit = ::println) {
    private val lines = Channel<String>(QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Removes control characters: lines can quote what a client sent, as libssh errors do. */
    fun enqueue(line: String) {
        lines.trySend(line.filter(::isDisplayable))
    }

    /** On the log thread, until [close]. */
    suspend fun drain() {
        for (line in lines) output(line)
    }

    /** Ends [drain] once the queued lines are written. */
    fun close() {
        lines.close()
    }
}
