package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.MIN_WRITE_INTERVAL
import kotlin.random.Random
import kotlin.time.Duration

// A gap varies from half to one and a half times the mean, so that the load has no rhythm of its own.
private const val GAP_SPREAD = 0.5

/** The pauses between one client's messages: around a [mean], never shorter than the server's limit allows. */
internal class Rhythm(private val mean: Duration, private val random: Random) {
    /** Returns the pause before the next message. */
    fun nextGap(): Duration = maxOf(mean * (1 - GAP_SPREAD + 2 * GAP_SPREAD * random.nextDouble()), MIN_WRITE_INTERVAL)
}
