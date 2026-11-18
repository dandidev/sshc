package io.github.dandidev.sshc.load.client

import kotlin.time.Duration

/** Keeps one client within the server's message limit by saying when it may write next: [interval] after the last. */
internal class WritePacer(private val interval: Duration) {
    private var nextAt = Duration.ZERO

    /** Returns when the client may write next. */
    fun nextWriteAt(): Duration = nextAt

    /** Returns whether the client may write at [now]. */
    fun mayWriteAt(now: Duration): Boolean = now >= nextAt

    /** Notes that the client wrote at [now]. */
    fun wrote(now: Duration) {
        nextAt = now + interval
    }
}
