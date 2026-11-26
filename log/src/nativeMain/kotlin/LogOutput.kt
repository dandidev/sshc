@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

package io.github.dandidev.sshc.log

import io.github.dandidev.sshc.log.internal.logQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

// How long a stop waits for the lines still queued.
private val LOG_FLUSH_TIMEOUT = 1.seconds

/**
 * The way out of the lines that [Log] queues: a thread of its own that writes them to stdout, as stdout can block and
 * the caller of [Log] must not. Whoever runs the process starts and stops it, from one thread.
 */
public object LogOutput {
    private var writer: Job? = null

    /** Starts the log thread, which writes the lines to stdout as they come; a second call throws. */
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

    /** Takes every line waiting to be written, oldest first, so that a test, which starts no thread, can read what was logged. */
    public fun takeQueued(): List<String> = logQueue.takeQueued()
}
