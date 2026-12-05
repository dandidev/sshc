package io.github.dandidev.sshc.house

import kotlin.time.Duration

/**
 * A [guest] whose join the club hasn't answered yet, waiting at the [Reception] [since] then: not in the house, so
 * they have no butler, and what they type is dropped. Reactor thread only.
 */
internal class PendingGuest(
    val guest: Guest,
    val since: Duration,
) {
    /** Whether the person has been told that they are waiting. */
    var isTold: Boolean = false
}
