package io.github.dandidev.sshc

import kotlin.time.Duration
import kotlin.time.DurationUnit

private const val MAX_TRACKED_SOURCES = 4096

/**
 * A rate limit that allows short bursts, and a steady rate beyond them.
 *
 * People write in bursts, so a plain "n per second" would punish normal use. The caller supplies
 * the time, so the limiter itself never reads a clock, and tests don't have to wait.
 */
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

/**
 * One [TokenBucket] per source address, for limits that must hold across connections.
 *
 * An attacker controls how many sources it shows, so the table is bounded: a source is forgotten
 * once its bucket has fully refilled, which loses nothing.
 */
class PerSourceLimiter(
    private val capacity: Int,
    private val refillPerSecond: Double,
    private val maxSources: Int = MAX_TRACKED_SOURCES,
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
