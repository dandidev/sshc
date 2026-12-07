package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.config.MIN_WRITE_INTERVAL
import kotlin.random.Random
import kotlin.time.Duration

// A gap varies from half to one and a half times the mean, so that the load has no rhythm of its own.
private const val GAP_SPREAD = 0.5

/** The pauses between one client's messages: around a [mean], never shorter than the server's limit allows. */
internal class Rhythm(private val mean: Duration, private val random: Random) {
    /**
     * Returns the pause before the first message: anywhere from none to the mean, so that the clients, who join at
     * different times, are at different points of their rhythm from the start, as the pauses are without one.
     */
    fun firstGap(): Duration = maxOf(mean * random.nextDouble(), MIN_WRITE_INTERVAL)

    /** Returns the pause before the next message. */
    fun nextGap(): Duration = maxOf(mean * (1 - GAP_SPREAD + 2 * GAP_SPREAD * random.nextDouble()), MIN_WRITE_INTERVAL)
}
