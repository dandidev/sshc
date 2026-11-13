package io.github.dandidev.sshc

import kotlin.time.Duration
import kotlin.time.DurationUnit

private const val MAX_TRACKED_SOURCES = 4096

/**
 * A rate limit that allows bursts, then a steady rate, as people write in bursts. The caller gives the time, so
 * tests don't wait.
 */
internal class TokenBucket(
    private val capacity: Int,
    private val refillPerSecond: Double,
    start: Duration,
) {
    private var tokens = capacity.toDouble()
    private var last = start

    /** Takes one token at [now]; returns false if none is left. */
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
 * A rate limit with one [TokenBucket] per source, in a bounded table: a source is forgotten once its bucket is
 * full again, which loses nothing.
 */
internal class PerSourceLimiter(
    private val capacity: Int,
    private val refillPerSecond: Double,
    private val maxSources: Int = MAX_TRACKED_SOURCES,
) {
    private class Source(val bucket: TokenBucket, var lastSeen: Duration)

    private val sources = mutableMapOf<String, Source>()

    val trackedSources: Int get() = sources.size

    /** Takes one token of [source] at [now]; returns false if none is left. */
    fun tryTake(source: String, now: Duration): Boolean {
        if (source !in sources && sources.size >= maxSources) forgetIdle(now)
        val entry = sources.getOrPut(source) { Source(TokenBucket(capacity, refillPerSecond, now), now) }
        entry.lastSeen = now
        return entry.bucket.tryTake(now)
    }

    private fun forgetIdle(now: Duration) {
        val fullRefill = capacity / refillPerSecond
        sources.values.removeAll { (now - it.lastSeen).toDouble(DurationUnit.SECONDS) >= fullRefill }
        // Every source is active: resetting beats refusing newcomers on a table an attacker filled.
        if (sources.size >= maxSources) sources.clear()
    }
}
