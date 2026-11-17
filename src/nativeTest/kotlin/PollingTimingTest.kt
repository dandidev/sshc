package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val TEST_INTERVAL = 500.milliseconds

/** The timing that has every visit checked at a fixed interval, whatever is signalled. */
class PollingTimingTest {
    private val timing = PollingTiming(start = Duration.ZERO, interval = TEST_INTERVAL)

    @Test
    fun `the loop waits for the rest of the interval`() {
        assertEquals(500, timing.timeoutMs(Duration.ZERO))
        assertEquals(300, timing.timeoutMs(200.milliseconds))
    }

    @Test
    fun `the loop doesn't wait once the interval is over`() {
        assertEquals(0, timing.timeoutMs(500.milliseconds))
        assertEquals(0, timing.timeoutMs(2.seconds))
    }

    @Test
    fun `a check is due when the interval is over and not before`() {
        assertFalse(timing.isCheckDue(499.milliseconds))
        assertTrue(timing.isCheckDue(500.milliseconds))
    }

    @Test
    fun `after a check the interval starts again`() {
        timing.afterCheck(600.milliseconds)
        assertFalse(timing.isCheckDue(1000.milliseconds))
        assertEquals(100, timing.timeoutMs(1000.milliseconds))
        assertTrue(timing.isCheckDue(1100.milliseconds))
    }

    @Test
    fun `a wake asked for changes nothing because the next check finds it`() {
        timing.wakeAt(10.seconds)
        assertEquals(500, timing.timeoutMs(Duration.ZERO))
    }

    @Test
    fun `the loop never waits without a limit`() {
        assertTrue(timing.timeoutMs(Duration.ZERO) != WAIT_WITHOUT_LIMIT)
    }
}
