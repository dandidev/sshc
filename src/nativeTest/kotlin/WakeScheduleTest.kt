package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val TEST_SLACK = 250.milliseconds

/** The times the reactor must wake at, with no clock and no loop: only what it is asked and told. */
class WakeScheduleTest {
    private val schedule = WakeSchedule(TEST_SLACK)

    @Test
    fun `with nothing scheduled the reactor waits without a limit`() {
        assertEquals(WAIT_WITHOUT_LIMIT, schedule.untilNextWake(Duration.ZERO))
    }

    @Test
    fun `a wake comes at its time plus the slack and never before its time`() {
        schedule.wakeAt(10.seconds)
        assertEquals(10_250, schedule.untilNextWake(Duration.ZERO))
    }

    @Test
    fun `a part of a millisecond is waited as a whole one`() {
        WakeSchedule(Duration.ZERO).run {
            wakeAt(1500.microseconds)
            assertEquals(2, untilNextWake(Duration.ZERO))
        }
    }

    @Test
    fun `a time that has passed is not waited for`() {
        schedule.wakeAt(10.seconds)
        assertEquals(0, schedule.untilNextWake(20.seconds))
    }

    @Test
    fun `the earliest time counts whatever order they came in`() {
        schedule.wakeAt(20.seconds)
        schedule.wakeAt(10.seconds)
        assertEquals(10_250, schedule.untilNextWake(Duration.ZERO))
    }

    @Test
    fun `ten times 3 ms apart are one wake`() {
        repeat(10) { schedule.wakeAt(10.seconds + (3 * it).milliseconds) }
        assertEquals(10_250, schedule.untilNextWake(Duration.ZERO))
        schedule.dropPassed(10_250.milliseconds)
        assertEquals(WAIT_WITHOUT_LIMIT, schedule.untilNextWake(10_250.milliseconds))
    }

    @Test
    fun `a time beyond the slack of the first is a wake of its own`() {
        schedule.wakeAt(10.seconds)
        schedule.wakeAt(11.seconds)
        schedule.dropPassed(10_250.milliseconds)
        assertEquals(1000, schedule.untilNextWake(10_250.milliseconds))
    }

    @Test
    fun `a wake early for another reason keeps a time that the slack still covers`() {
        schedule.wakeAt(10.seconds)
        schedule.wakeAt(10_200.milliseconds)
        schedule.dropPassed(10_100.milliseconds)
        assertEquals(150, schedule.untilNextWake(10_100.milliseconds), "the second time would be lost")
    }

    @Test
    fun `a stream of times does not grow it beyond one for each slack`() {
        repeat(10_000) { schedule.wakeAt(10.seconds + it.milliseconds) }
        assertTrue(schedule.size <= 10_000 / 250 + 1, "${schedule.size} times kept")
    }
}
