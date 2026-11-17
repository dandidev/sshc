package io.github.dandidev.sshc

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** How often [PollingTiming] has every visit checked, and so how late what nothing signals can be noticed. */
internal val CHECK_INTERVAL = 500.milliseconds

/**
 * The [LoopTiming] that has every visit checked each [interval], counted from [start], whatever is signalled:
 * what nothing signals, such as a time that runs out, is found at the next check, so [wakeAt] needs to do
 * nothing. The loop never waits longer than the interval.
 */
internal class PollingTiming(start: Duration, private val interval: Duration = CHECK_INTERVAL) : LoopTiming {
    private var lastCheck = start

    override fun wakeAt(due: Duration) {}

    override fun timeoutMs(now: Duration): Int =
        (interval - (now - lastCheck)).inWholeMilliseconds.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    override fun afterPoll(now: Duration) {}

    override fun isCheckDue(now: Duration) = now - lastCheck >= interval

    override fun afterCheck(now: Duration) {
        lastCheck = now
    }
}
