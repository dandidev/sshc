package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.ssh.RefusedRequest
import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlin.time.Clock
import kotlin.time.Instant

private const val QUEUE_CAPACITY = 1024
// A tab can't show, so it never stays in a field: a field that may hold anything a client sent can't add a column.
private const val FIELD_SEPARATOR = '\t'
private const val NO_ERROR = "no error"

/**
 * The server's log: the one place that turns a [LogEntry] into a line, with the fields in one format, separated by
 * tabs, and nothing a client sent able to add a field or a control character, a user name kept byte for byte, and that holds the lines in a bounded queue for the log
 * thread, as stdout can block and the reactor must not. When the queue is full, the oldest lines go. A line starts
 * with the time from [now]; the columns are the same in every line. [queue] is called by the owner of what
 * happened, and [drain] runs on the log thread.
 */
internal class Log(
    private val output: (String) -> Unit = ::println,
    private val now: () -> Instant = { Clock.System.now() },
) {
    private val lines = Channel<String>(QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Queues the line for [entry], whose fields can quote what a client sent. */
    fun queue(entry: LogEntry) {
        lines.trySend(lineOf(entry))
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
            row("CONNECT", connection = entry.connection.toString(), address = entry.clientAddress, fingerprint = entry.fingerprint, name = escapedForLog(entry.sshUsername.toBytes()), nick = nick, result = result)
        }
        is LogEntry.Left -> {
            val (result, detail) = when (val reason = entry.reason) {
                LeaveReason.Quit -> "QUIT" to ""
                is LeaveReason.Dropped -> "DROPPED" to reason.reason.name
                is LeaveReason.Lost -> "LOST" to (reason.error ?: NO_ERROR)
                LeaveReason.Shutdown -> "SHUTDOWN" to ""
            }
            row("LEAVE", connection = entry.connection.toString(), result = result, detail = detail)
        }
        is LogEntry.Auth ->
            row("AUTH", address = entry.clientAddress, fingerprint = entry.keyFingerprint.orEmpty(), name = escapedForLog(entry.sshUsername.toBytes()), result = entry.result.name)
        is LogEntry.RequestRefused -> {
            val result = when (entry.request) {
                RefusedRequest.EXEC -> "EXEC_REFUSED"
                RefusedRequest.OTHER -> "REQUEST_REFUSED"
            }
            row("REQUEST", address = entry.clientAddress, fingerprint = entry.keyFingerprint, name = escapedForLog(entry.sshUsername.toBytes()), result = result)
        }
        is LogEntry.LoginFailed -> row("LOGIN_FAILED", address = entry.clientAddress, result = entry.end.name, detail = entry.error.orEmpty())
        is LogEntry.LoginDropped -> row("DROP", address = entry.clientAddress, result = entry.reason.name)
        is LogEntry.NickChange ->
            // the nick asked for is as the person typed it, so it is escaped as a name is
            row("NICK_CHANGE", connection = entry.connection.toString(), nick = escapedForLog(entry.nick.encodeToByteArray()), result = entry.result.name, detail = entry.oldNick)
        is LogEntry.Note -> row("NOTE", detail = entry.text)
    }

    private fun row(
        event: String,
        connection: String = "",
        address: String = "",
        fingerprint: String = "",
        name: String = "",
        nick: String = "",
        result: String = "",
        detail: String = "",
    ): String = listOf(now().toString(), event, connection, address, fingerprint, name, nick, result, detail)
        .joinToString(FIELD_SEPARATOR.toString()) { field -> field.filter(::isDisplayable) }
}
