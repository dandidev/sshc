package io.github.dandidev.sshc

import kotlin.time.Duration

/**
 * The [LoopTiming] that wakes at the times asked for through [wakeAt], kept in a [schedule], and otherwise waits
 * without a limit: there is no periodic check, as whatever the loop must act on signals or has a time here.
 */
internal class ScheduledTiming(private val schedule: WakeSchedule = WakeSchedule()) : LoopTiming {
    override fun wakeAt(due: Duration) = schedule.wakeAt(due)

    override fun timeoutMs(now: Duration): Int = schedule.untilNextWake(now)

    override fun afterPoll(now: Duration) = schedule.dropPassed(now)

    override fun isCheckDue(now: Duration) = false

    override fun afterCheck(now: Duration) {}
}
