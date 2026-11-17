package io.github.dandidev.sshc

import kotlin.time.Duration

/**
 * When the event loop wakes without a signal, so that the loop is the same whichever way it is timed: it decides
 * only how long to wait when it has no work, and what to forget right after the poll. Reactor thread only.
 */
internal interface LoopTiming {
    /** Tells the timing of a [due] time at which something runs out without a signal, such as a login's limit. */
    fun wakeAt(due: Duration)

    /** Returns how many milliseconds the loop may wait from [now] when it has no work, or [WAIT_WITHOUT_LIMIT]. */
    fun timeoutMs(now: Duration): Int

    /** Tells the timing that the poll returned at [now], read before anyone looks at a deadline. */
    fun afterPoll(now: Duration)

    /** Returns whether every visit is to be checked at [now], for what nothing signals; see [afterCheck]. */
    fun isCheckDue(now: Duration): Boolean

    /** Tells the timing that every visit was just checked, at [now]. */
    fun afterCheck(now: Duration)
}
