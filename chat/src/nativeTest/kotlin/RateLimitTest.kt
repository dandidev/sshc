package io.github.dandidev.sshc.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The burst and refill behaviour of the limiters, without waiting for a real clock. */
class RateLimitTest {
    private fun bucket() = TokenBucket(capacity = 3, refillPerSecond = 1.0, start = Duration.ZERO)

    @Test
    fun `allows burst then refuses`() {
        val b = bucket()
        assertEquals(3, (1..10).count { b.tryTake(Duration.ZERO) })
    }

    @Test
    fun `refills over time`() {
        val b = bucket()
        repeat(3) { b.tryTake(Duration.ZERO) }
        assertFalse(b.tryTake(500.milliseconds))
        assertTrue(b.tryTake(1.seconds))
        assertFalse(b.tryTake(1.seconds))
    }

    @Test
    fun `refused attempts do not delay refill`() {
        val b = bucket()
        repeat(3) { b.tryTake(Duration.ZERO) }
        repeat(5) { assertFalse(b.tryTake(100.milliseconds * it)) }
        assertTrue(b.tryTake(1.seconds))
    }

    @Test
    fun `long idle does not exceed capacity`() {
        val b = bucket()
        assertEquals(3, (1..10).count { b.tryTake(1000.seconds) })
    }

    @Test
    fun `sources have separate budgets`() {
        val l = PerSourceLimiter(capacity = 1, refillPerSecond = 1.0)
        assertTrue(l.tryTake("a", Duration.ZERO))
        assertFalse(l.tryTake("a", Duration.ZERO))
        assertTrue(l.tryTake("b", Duration.ZERO))
    }

    @Test
    fun `forgets idle sources when full`() {
        val l = PerSourceLimiter(capacity = 1, refillPerSecond = 1.0, maxSources = 2)
        l.tryTake("a", Duration.ZERO)
        l.tryTake("b", 5.seconds)
        l.tryTake("c", 5.seconds) // "a" has refilled and goes, "b" is still spent and stays
        assertEquals(2, l.trackedSources)
        assertFalse(l.tryTake("b", 5.seconds))
    }

    @Test
    fun `table stays bounded when all sources are active`() {
        val l = PerSourceLimiter(capacity = 1, refillPerSecond = 1.0, maxSources = 10)
        repeat(1000) { l.tryTake("ip$it", Duration.ZERO) }
        assertTrue(l.trackedSources <= 10)
    }
}
