package io.github.dandidev.sshc

import kotlin.time.Duration
import kotlin.time.DurationUnit

const val MESSAGE_BURST = 8
const val MESSAGES_PER_SECOND = 1.0

// Token bucket: allows short bursts, and a steady rate beyond them.
// The caller supplies the time, so the limiter itself never reads a clock.
class TokenBucket(
    private val capacity: Int,
    private val refillPerSecond: Double,
    start: Duration,
) {
    private var tokens = capacity.toDouble()
    private var last = start

    fun tryTake(now: Duration): Boolean {
        val elapsed = (now - last).toDouble(DurationUnit.SECONDS)
        tokens = minOf(capacity.toDouble(), tokens + elapsed * refillPerSecond)
        last = now
        if (tokens < 1.0) return false
        tokens -= 1.0
        return true
    }
}
