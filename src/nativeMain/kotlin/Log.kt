package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlin.time.Clock
import kotlin.time.Instant

private const val QUEUE_CAPACITY = 1024
private const val FIELD_SEPARATOR = ';'
private const val SEPARATOR_REPLACEMENT = '_'
private const val NO_ERROR = "no error"

/**
 * The server's log: the one place that turns a [LogEntry] into a line, with the fields in one format and nothing
 * a client sent able to add a field or a control character, and that holds the lines in a bounded queue for the log
 * thread, as stdout can block and the reactor must not. When the queue is full, the oldest lines go. A line starts
 * with the time from [now]; the columns are the same in every line. [queue] is called by the owner of what
 * happened, and [drain] runs on the log thread.
 */
internal class Log(
    private val output: (String) -> Unit = ::println,
    private val now: () -> Instant = { Clock.System.now() },
) {
    private val lines = Channel<String>(QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Queues the line for [entry], without control characters, as a line can quote what a client sent. */
    fun queue(entry: LogEntry) {
        lines.trySend(lineOf(entry).filter(::isDisplayable))
    }

    /** Writes the lines to the output until [close]; runs on the log thread. */
    suspend fun drain() {
        for (line in lines) output(line)
    }

    /** Ends [drain] once the queued lines are written. */
    fun close() {
        lines.close()
    }

    // Every line has the same columns in the same order, empty where one means nothing for that line, so that nothing is
    // said twice: the identity of a person is in the line of their connection, and a later line only names the connection.
    private fun lineOf(entry: LogEntry): String = when (entry) {
        is LogEntry.Connected -> {
            val (result, nick) = when (val admission = entry.admission) {
                is Admission.Admitted -> "ADMITTED" to admission.nick
                Admission.NickNotAllowed -> "NICK_NOT_ALLOWED" to ""
                Admission.AlreadyIn -> "ALREADY_IN" to ""
                is Admission.NickTaken -> "NICK_TAKEN" to admission.nick
            }
            row("CONNECT", connection = entry.connection.toString(), ip = entry.ipAddress, fingerprint = entry.fingerprint, name = entry.sshUsername, nick = nick, result = result)
        }
        is LogEntry.Left -> {
            val (result, detail) = when (val reason = entry.reason) {
                LeaveReason.Quit -> "QUIT" to ""
                is LeaveReason.Dropped -> "DROPPED" to reason.reason.name
                is LeaveReason.Lost -> "LOST" to (reason.error ?: NO_ERROR)
            }
            row("LEAVE", connection = entry.connection.toString(), result = result, detail = detail)
        }
        is LogEntry.LoginDropped -> row("DROP", ip = entry.ipAddress, result = entry.reason.name)
        is LogEntry.Note -> row("NOTE", detail = entry.text)
    }

    private fun row(
        event: String,
        connection: String = "",
        ip: String = "",
        fingerprint: String = "",
        name: String = "",
        nick: String = "",
        result: String = "",
        detail: String = "",
    ): String = listOf(now().toString(), event, connection, ip, fingerprint, name, nick, result, detail)
        .joinToString(FIELD_SEPARATOR.toString()) { it.replace(FIELD_SEPARATOR, SEPARATOR_REPLACEMENT) }
}
