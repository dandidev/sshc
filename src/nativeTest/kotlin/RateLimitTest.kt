package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RateLimitTest {
    private fun bucket() = TokenBucket(capacity = 3, refillPerSecond = 1.0, start = Duration.ZERO)

    @Test
    fun allowsBurstThenRefuses() {
        val b = bucket()
        assertEquals(3, (1..10).count { b.tryTake(Duration.ZERO) })
    }

    @Test
    fun refillsOverTime() {
        val b = bucket()
        repeat(3) { b.tryTake(Duration.ZERO) }
        assertFalse(b.tryTake(500.milliseconds))
        assertTrue(b.tryTake(1.seconds))
        assertFalse(b.tryTake(1.seconds))
    }

    @Test
    fun refusedAttemptsDoNotDelayRefill() {
        val b = bucket()
        repeat(3) { b.tryTake(Duration.ZERO) }
        repeat(5) { assertFalse(b.tryTake(100.milliseconds * it)) }
        assertTrue(b.tryTake(1.seconds))
    }

    @Test
    fun longIdleDoesNotExceedCapacity() {
        val b = bucket()
        assertEquals(3, (1..10).count { b.tryTake(1000.seconds) })
    }
}
