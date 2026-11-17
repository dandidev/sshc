package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The timing that wakes at the times asked for, through its schedule, and otherwise waits without a limit. */
class ScheduledTimingTest {
    private val timing = ScheduledTiming(WakeSchedule(250.milliseconds))

    @Test
    fun `with no time asked for the loop waits without a limit`() {
        assertEquals(WAIT_WITHOUT_LIMIT, timing.timeoutMs(Duration.ZERO))
    }

    @Test
    fun `a time asked for is waited for plus the slack`() {
        timing.wakeAt(10.seconds)
        assertEquals(10_250, timing.timeoutMs(Duration.ZERO))
    }

    @Test
    fun `no check of every visit is ever due`() {
        assertFalse(timing.isCheckDue(Duration.ZERO))
        assertFalse(timing.isCheckDue(1000.seconds))
    }

    @Test
    fun `a time whose wake has come is forgotten after the poll`() {
        timing.wakeAt(10.seconds)
        timing.afterPoll(10_250.milliseconds)
        assertEquals(WAIT_WITHOUT_LIMIT, timing.timeoutMs(10_250.milliseconds))
    }
}
