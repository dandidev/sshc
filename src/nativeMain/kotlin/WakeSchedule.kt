package io.github.dandidev.sshc

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** How much later than its time a wake may come, so that times near each other share one wake; never earlier. */
internal val WAKE_SLACK = 250.milliseconds

/** What [WakeSchedule.untilNextWake] gives when nothing is scheduled: wait without a limit. */
internal const val WAIT_WITHOUT_LIMIT = -1

private const val NANOS_PER_MILLI = 1_000_000L

/**
 * The times the reactor must wake at, which nothing else signals: a login's limit, a quit's grace, a lost
 * connection's grace. It only holds times; at each wake the owners look at their own deadlines, so a time that
 * wakes for nothing does no harm. A wake comes [slack] after the earliest time and never before it, so the times
 * within [slack] of one another, such as ten 3 ms apart, are one wake. Reactor thread only.
 */
internal class WakeSchedule(private val slack: Duration = WAKE_SLACK) {
    // Each time here covers the later ones within [slack] of it, which are not kept. Each kind of deadline is
    // always the same time ahead, so its times only grow, and at most one is kept for each [slack] of its span:
    // that bounds the list, whatever the clients do.
    private val times = mutableListOf<Duration>()

    /** How many times are kept. */
    val size: Int get() = times.size

    /** Asks for a wake no earlier than [due]; nothing is kept if a time already kept covers it. */
    fun wakeAt(due: Duration) {
        if (times.none { it <= due && due <= it + slack }) times += due
    }

    /**
     * Returns how many whole milliseconds to wait from [now], 0 if the wake is overdue, or [WAIT_WITHOUT_LIMIT] if
     * nothing is scheduled.
     */
    fun untilNextWake(now: Duration): Int {
        val first = times.minOrNull() ?: return WAIT_WITHOUT_LIMIT
        val nanos = (first + slack - now).inWholeNanoseconds
        return ((nanos + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Forgets the times whose wake has come by [now]. [now] must be read before the owners look at their
     * deadlines, so that each of them sees what is forgotten here as due.
     */
    fun dropPassed(now: Duration) {
        times.removeAll { it + slack <= now }
    }
}
