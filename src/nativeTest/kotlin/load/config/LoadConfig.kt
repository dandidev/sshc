package io.github.dandidev.sshc.load.config

import io.github.dandidev.sshc.protection.MESSAGES_PER_SECOND
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// How much longer than the server's limit needs a bot waits between its messages: at the limit, a clock that is a
// little off would be refused.
private const val WRITE_INTERVAL_MARGIN = 1.25

/** The least time between two messages of one bot, so that the server's message limit never refuses one. */
internal val MIN_WRITE_INTERVAL: Duration = (WRITE_INTERVAL_MARGIN / MESSAGES_PER_SECOND).seconds

/**
 * What one load run does: a realistic chat of bots in one room, on an unmodified server, from one machine.
 *
 * The server limits each address, so the bots spread over loopback addresses from 127.0.0.2, leaving
 * 127.0.0.1 and a few spare connections to the people who join and watch. A few users talk a lot, most
 * now and then, and some only read, as in a real room. Each run needs a freshly started server.
 */
internal data class LoadConfig(
    /** The number of bots that take part. */
    val users: Int = DEFAULT_USERS,
    /** The length of the whole run, joining included. */
    val duration: Duration = 20.minutes,
    /** The time from the start of the chat within which every bot joins, each at a random moment. */
    val joinWindow: Duration = 2.minutes,
    /** The time before the end of the chat within which every bot leaves for the last time, each at a random moment. */
    val leaveWindow: Duration = joinWindow,
    /** The shortest pause between two messages in the room. */
    val minGap: Duration = 1.seconds,
    /** The longest pause between two messages in the room. */
    val maxGap: Duration = 5.seconds,
    /** The seed the random choices derive from, so that a run can be repeated. */
    val seed: Int = 1,
    /**
     * The time the server runs alone before the first bot joins, to measure what it holds with no bots; the [duration]
     * starts after it.
     */
    val settleBefore: Duration = 2.minutes,
    /** The time the server runs on after the last bot has quit, to see whether it gave back what the visits took. */
    val settleAfter: Duration = 2.minutes,
    /**
     * About the time a bot stays in the chat before it leaves and, after a while, comes back, or infinite if the bots
     * stay to the end. A stay varies from half to one and a half times this.
     */
    val stay: Duration = Duration.INFINITE,
    /** About the time a bot that has left stays away before it joins again, varying in the same way. */
    val away: Duration = 30.seconds,
    /**
     * The share of the leaves that are a crash or a reset instead of a quit, to see that the server frees what such a
     * connection held.
     */
    val abrupt: Double = 0.0,
    /** The most bots present at once in the crowd scenario, which plans its visits to stay within it. */
    val maxPresent: Int = DEFAULT_MAX_PRESENT,
) {
    init {
        require(users in MIN_USERS..MAX_BOTS) { "users must be between $MIN_USERS and $MAX_BOTS, got $users" }
        require(duration.isPositive()) { "the duration must be positive, got $duration" }
        require(!joinWindow.isNegative() && joinWindow < duration) { "the join window must fit in the duration, got $joinWindow" }
        require(!leaveWindow.isNegative() && joinWindow + leaveWindow <= duration) {
            "the join and leave windows must fit in the duration together, got $joinWindow and $leaveWindow"
        }
        require(!settleBefore.isNegative() && !settleAfter.isNegative()) { "the waits must not be negative, got $settleBefore and $settleAfter" }
        require(stay.isPositive() && away.isPositive()) { "the stay and the time away must be positive, got $stay and $away" }
        require(maxPresent >= 1) { "the most present must be at least 1, got $maxPresent" }
        require(abrupt in 0.0..1.0) { "the share of abrupt leaves must be between 0 and 1, got $abrupt" }
        require(minGap.isPositive() && maxGap >= minGap) { "the gaps must be positive and in order, got $minGap - $maxGap" }
    }

    companion object {
        const val DEFAULT_USERS = 20
        const val DEFAULT_MAX_PRESENT = 150
        const val MIN_USERS = 2
    }
}
