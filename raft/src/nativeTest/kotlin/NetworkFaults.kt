package io.github.dandidev.sshc.raft

import kotlin.time.Duration

/**
 * What a simulated network does wrong: the share of messages it loses, from 0 to 1, and the most a message is held up
 * beyond the usual delay, which also lets two messages overtake each other.
 */
internal data class NetworkFaults(val lossRate: Double = 0.0, val extraDelay: Duration = Duration.ZERO) {
    init {
        require(lossRate in 0.0..<1.0) { "a loss rate is from 0 up to 1, not $lossRate" }
        require(!extraDelay.isNegative()) { "an extra delay is not negative" }
    }
}
