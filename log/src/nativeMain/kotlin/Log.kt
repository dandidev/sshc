@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

package io.github.dandidev.sshc.log

import io.github.dandidev.sshc.log.internal.logQueue
import io.github.dandidev.sshc.text.DisplayText.isDisplayable
import io.github.dandidev.sshc.text.RawText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

// A column with nothing to say.
private const val ABSENT = "-"

private const val QUOTE = '\''

// How long a stop waits for the lines still queued.
private val LOG_FLUSH_TIMEOUT = 1.seconds

/**
 * The log of the process, and the one way into the module: it is called where there is something to tell, and a thread
 * of its own writes the lines to stdout, as stdout can block and the caller must not. A line is the time, the level,
 * the client's address, the fingerprint of its key, its nick, the event and the message, with a dash for what the
 * caller doesn't know, without anything that could start another line or act on a terminal. Only the exception of an
 * error follows its line, as it is. A nick is quoted here; whatever else a client chose goes into a message through
 * [quoted]. An object, so that any module can call it without being handed one; any thread may log, and no call
 * waits; whoever runs the process starts and stops the thread, from one thread.
 */
public object Log {
    private enum class Level { INFO, ERROR }

    private var writer: Job? = null

    /** Starts the thread that writes the lines to stdout as they come; a second call throws. */
    public fun start() {
        check(writer == null) { "the log is started once" }
        writer = CoroutineScope(newSingleThreadContext("log")).launch { logQueue.drain(::println) }
    }

    /**
     * Has the lines still queued written, and returns when they are or after a short time, as a stalled stdout must not
     * hold up the exit; the process has to end, as the log thread may still be stuck. Nothing logged afterwards is kept.
     */
    public fun stop() {
        logQueue.close()
        runBlocking { withTimeoutOrNull(LOG_FLUSH_TIMEOUT) { writer?.join() } }
    }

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

    /** Returns [value], which a client chose, between quotes that it can't end, for the text of a log line. */
    public fun quoted(value: String): String = quoted(RawText(value.encodeToByteArray()))

    /** Returns [text], which a client sent, as the other [quoted] does a value, without losing a byte that is none. */
    public fun quoted(text: RawText): String = "$QUOTE${text.escaped(delimiter = QUOTE)}$QUOTE"

    /** Takes every line waiting to be written, oldest first, so that a test, which starts no thread, can read what was logged. */
    public fun takeQueued(): List<String> = logQueue.takeQueued()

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
