package io.github.dandidev.sshc.load

import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

private const val BUCKETS_PER_DOUBLING = 8
private const val DOUBLINGS = 36 // from 1 µs to about 19 hours
private const val BUCKET_COUNT = BUCKETS_PER_DOUBLING * DOUBLINGS
private const val SMALLEST_MICROS = 1L
private const val BASE = 2.0

/**
 * Collects latencies and answers percentile questions, in fixed memory.
 *
 * A long run delivers millions of messages, so it can't keep every sample. Buckets that grow with the
 * value keep the relative error at about 9%, and a percentile is the top of its bucket: it may
 * overstate a latency, but never hides one.
 */
internal class LatencyHistogram {
    private val counts = LongArray(BUCKET_COUNT)

    /** How many latencies were recorded since the last [reset]. */
    var count = 0L
        private set

    /** Adds [latency]; one too long for the last bucket counts there. */
    fun record(latency: Duration) {
        val micros = latency.inWholeMicroseconds.coerceAtLeast(SMALLEST_MICROS)
        counts[(log2(micros.toDouble()) * BUCKETS_PER_DOUBLING).toInt().coerceAtMost(BUCKET_COUNT - 1)]++
        count++
    }

    /** The latency that the share [fraction] (between 0 and 1) of the samples stayed under, or null with no samples. */
    fun percentileOrNull(fraction: Double): Duration? {
        if (count == 0L) return null
        val rank = ceil(fraction * count).toLong().coerceAtLeast(1)
        var seen = 0L
        val bucket = counts.indexOfFirst { bucketCount ->
            seen += bucketCount
            seen >= rank
        }
        return BASE.pow((bucket + 1).toDouble() / BUCKETS_PER_DOUBLING).microseconds
    }

    /** Adds all the samples of [other], so that several periods can be read as one. */
    fun addAll(other: LatencyHistogram) {
        for (bucket in counts.indices) counts[bucket] += other.counts[bucket]
        count += other.count
    }

    /** Forgets all samples, so that the next period starts empty. */
    fun reset() {
        counts.fill(0)
        count = 0
    }
}
