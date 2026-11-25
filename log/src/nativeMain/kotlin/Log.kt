package io.github.dandidev.sshc.log

import io.github.dandidev.sshc.log.internal.LogQueue
import io.github.dandidev.sshc.log.internal.QUOTE
import io.github.dandidev.sshc.log.internal.escaped
import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlin.time.Clock

/**
 * The log of the process, called where there is something to tell: a line is the time, the level and the text, without
 * anything that could start another line or act on a terminal. An object, so that any module can call it without being
 * handed one. [info] and [error] may be called from any thread and never wait; [drain] runs on the log thread, as
 * stdout can block.
 */
public object Log {
    private enum class Level { INFO, ERROR }

    private val queue = LogQueue()

    /** Queues [text] about what happened, whatever a client did included, such as a refusal or a drop. */
    public fun info(text: String) {
        write(Level.INFO, text)
    }

    /** Queues [text] about a failure of the server itself, which whoever runs it has to act on. */
    public fun error(text: String) {
        write(Level.ERROR, text)
    }

    /** Returns [value], which a client chose, between quotes that it can't end, for the text of a line. */
    public fun quoted(value: String): String = quoted(value.encodeToByteArray())

    /** Returns [bytes], which a client sent, as [quoted] does a text, without losing a byte that is none. */
    public fun quoted(bytes: ByteArray): String = "$QUOTE${escaped(bytes)}$QUOTE"

    /** Writes the queued lines to stdout until [close]; runs on the log thread. */
    public suspend fun drain() {
        queue.drain(::println)
    }

    /** Ends [drain] once the queued lines are written; nothing logged afterwards is kept. */
    public fun close() {
        queue.close()
    }

    /** Takes every line waiting to be written, oldest first, so that a test can read what was logged. */
    public fun takeQueued(): List<String> = queue.takeQueued()

    private fun write(level: Level, text: String) {
        queue.queue("${Clock.System.now()} $level ${text.filter(::isDisplayable)}")
    }
}
