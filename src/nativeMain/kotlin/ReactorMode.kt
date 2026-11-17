package io.github.dandidev.sshc

import kotlin.time.Duration

/** How the event loop is timed, chosen where the program starts so that the two ways can be measured one against the other. */
internal enum class ReactorMode {
    /** The loop sleeps until a client signals or the next time in a schedule: no periodic check. */
    SCHEDULED,

    /** The loop has every visit checked every [CHECK_INTERVAL], as it did before the schedule. */
    POLLING,
}

/** Returns the [LoopTiming] of [mode], whose interval, if it has one, is counted from the time of [clock] now. */
internal fun timingFor(mode: ReactorMode, clock: () -> Duration): LoopTiming = when (mode) {
    ReactorMode.SCHEDULED -> ScheduledTiming()
    ReactorMode.POLLING -> PollingTiming(start = clock())
}
