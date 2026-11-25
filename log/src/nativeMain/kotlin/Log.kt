package io.github.dandidev.sshc.log

import io.github.dandidev.sshc.log.internal.logQueue
import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable
import kotlin.time.Clock

/**
 * The log of the process, called where there is something to tell: a line is the time, the level and the text, without
 * anything that could start another line or act on a terminal. Whatever a client chose goes into a text through
 * [quoted]. An object, so that any module can call it without being handed one; any thread may call it, and no call
 * waits. [LogOutput] gets the lines out.
 */
public object Log {
    private enum class Level { INFO, ERROR }

    /** Queues [text] about what happened, whatever a client did included, such as a refusal or a drop. */
    public fun info(text: String) {
        write(Level.INFO, text)
    }

    /** Queues [text] about a failure of the server itself, which whoever runs it has to act on. */
    public fun error(text: String) {
        write(Level.ERROR, text)
    }

    private fun write(level: Level, text: String) {
        logQueue.queue("${Clock.System.now()} $level ${text.filter(::isDisplayable)}")
    }
}
