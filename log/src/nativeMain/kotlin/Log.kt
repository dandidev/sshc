package io.github.dandidev.sshc.log

import io.github.dandidev.sshc.log.internal.logQueue
import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlin.time.Clock

// A column with nothing to say.
private const val ABSENT = "-"

/**
 * The log of the process, called where there is something to tell: a line is the time, the level, the client's address,
 * the fingerprint of its key, its nick, the event and the message, with a dash for what the caller doesn't know,
 * without anything that could start another line or act on a terminal. Only the exception of an error follows its
 * line, as it is. A nick is quoted here; whatever else a client chose goes into a message through [quoted]. An object,
 * so that any module can call it without being handed one; any thread may call it, and no call waits. [LogOutput] gets
 * the lines out.
 */
public object Log {
    private enum class Level { INFO, ERROR }

    /**
     * Queues a line about what happened, whatever a client did included, such as a refusal or a drop. The [event] is
     * one of the caller's own, written as its name in lower case.
     */
    public fun info(
        event: Enum<*>,
        message: String,
        address: String? = null,
        fingerprint: String? = null,
        nick: String? = null,
    ) {
        write(Level.INFO, columns(event, message, address, fingerprint, nick))
    }

    /** Queues a line as [info] does, about a failure of the server itself, which whoever runs it has to act on. */
    public fun error(
        event: Enum<*>,
        message: String,
        address: String? = null,
        fingerprint: String? = null,
        nick: String? = null,
    ) {
        write(Level.ERROR, columns(event, message, address, fingerprint, nick))
    }

    /** Queues an error line as the other [error] does, followed by [cause] with its stack trace and causes, as it is. */
    public fun error(
        event: Enum<*>,
        message: String,
        address: String? = null,
        fingerprint: String? = null,
        nick: String? = null,
        cause: Throwable,
    ) {
        write(Level.ERROR, columns(event, message, address, fingerprint, nick), cause)
    }

    /** Queues [text] about what happened, whatever a client did included, such as a refusal or a drop. */
    public fun info(text: String) {
        write(Level.INFO, text)
    }

    /** Queues [text] about a failure of the server itself, which whoever runs it has to act on. */
    public fun error(text: String) {
        write(Level.ERROR, text)
    }

    private fun columns(event: Enum<*>, message: String, address: String?, fingerprint: String?, nick: String?): String {
        val nickColumn = nick?.let { quoted(it) }
        return "${address ?: ABSENT} ${fingerprint ?: ABSENT} ${nickColumn ?: ABSENT} ${event.name.lowercase()} $message"
    }

    // One entry of the queue, so that nothing comes between a line and its exception.
    private fun write(level: Level, text: String, cause: Throwable? = null) {
        val line = "${Clock.System.now()} $level ${text.filter(::isDisplayable)}"
        logQueue.queue(if (cause == null) line else "$line\n${cause.stackTraceToString().trimEnd()}")
    }
}
