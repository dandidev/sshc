package io.github.dandidev.sshc

import kotlin.time.Duration
import kotlin.time.DurationUnit

const val MESSAGE_BURST = 8
const val MESSAGES_PER_SECOND = 1.0

// Each connection that reaches the chat is announced to everyone, so reconnecting is a way to spam.
const val CONNECT_BURST = 20
const val CONNECTS_PER_SECOND = 0.2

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


// One token bucket per source address, for limits that must hold across connections.
// Forgets a source once its bucket has fully refilled, so the map stays small.
class PerSourceLimiter(
    private val capacity: Int,
    private val refillPerSecond: Double,
    private val maxSources: Int = 4096,
) {
    private class Source(val bucket: TokenBucket, var lastSeen: Duration)

    private val sources = mutableMapOf<String, Source>()

    fun tryTake(source: String, now: Duration): Boolean {
        if (source !in sources && sources.size >= maxSources) forgetIdle(now)
        val entry = sources.getOrPut(source) { Source(TokenBucket(capacity, refillPerSecond, now), now) }
        entry.lastSeen = now
        return entry.bucket.tryTake(now)
    }

    val trackedSources: Int get() = sources.size

    private fun forgetIdle(now: Duration) {
        val fullRefill = capacity / refillPerSecond
        sources.values.removeAll { (now - it.lastSeen).toDouble(DurationUnit.SECONDS) >= fullRefill }
        // Every source is active: resetting beats refusing newcomers on a table an attacker filled.
        if (sources.size >= maxSources) sources.clear()
    }
}
