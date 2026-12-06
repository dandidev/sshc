package io.github.dandidev.sshc.house

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// How long something goes unanswered by the club before the person is told, and before the house gives it up: the
// same for a join and for a line.
internal val WAITING_TOLD_AFTER = 300.milliseconds
internal val GIVEN_UP_AFTER = 10.seconds

/**
 * A wait for the club's answer that began at [since]: when the person is to be told and when it is given up, and the
 * one home of those times. Reactor thread only.
 */
internal class Waiting(private val since: Duration) {
    /** Whether the person has been told that they are waiting. */
    var isTold: Boolean = false
        private set

    /** The time the wait is next to be seen to: when the person is told, and then when it is given up. */
    val dueAt: Duration get() = since + if (isTold) GIVEN_UP_AFTER else WAITING_TOLD_AFTER

    /** Whether the person is to be told by [now], and hasn't been. */
    fun isToBeTold(now: Duration): Boolean = !isTold && now - since >= WAITING_TOLD_AFTER

    /** Whether the wait is given up by [now]. */
    fun isGivenUp(now: Duration): Boolean = now - since >= GIVEN_UP_AFTER

    /** Notes that the person has been told. */
    fun markTold() {
        isTold = true
    }
}
