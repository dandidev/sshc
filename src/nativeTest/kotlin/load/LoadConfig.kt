package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.MESSAGES_PER_SECOND
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

private const val LOOPBACK_PREFIX = "127.0.0."
private const val FIRST_BOT_HOST = 2 // 127.0.0.1 is left to the people who join
private const val LAST_LOOPBACK_HOST = 254
private const val SPARE_CONNECTIONS = 5
private const val COMING_AND_GOING_SLACK_DIVISOR = 4
private const val TALKER_SHARE_OF_USERS = 0.15
private const val READER_SHARE_OF_USERS = 0.25

/** The share of the messages that the talkers write together; the occasional users write the rest. */
internal const val TALKER_MESSAGE_SHARE = 0.6

// How much longer than the server's limit needs a bot waits between its messages: at the limit, a clock that is a
// little off would be refused.
private const val WRITE_INTERVAL_MARGIN = 1.25

/** The least time between two messages of one bot, so that the server's message limit never refuses one. */
internal val MIN_WRITE_INTERVAL: Duration = (WRITE_INTERVAL_MARGIN / MESSAGES_PER_SECOND).seconds

/** What a simulated user does in the room. */
internal enum class Role { TALKER, OCCASIONAL, READER, PRIVATE }

/**
 * What one load run does: a realistic chat of bots in one room, on an unmodified server, from one machine.
 *
 * The server limits each address, so the bots spread over loopback addresses from 127.0.0.2, leaving
 * 127.0.0.1 and a few spare connections to the people who join and watch. A few users talk a lot, most
 * now and then, and some only read, as in a real room. Each run needs a freshly started server.
 *
 * @property users how many bots take part.
 * @property duration how long the whole run lasts, joining included.
 * @property joinWindow the time from the start of the chat within which every bot joins, each at a random moment.
 * @property settleBefore how long the server runs alone before the first bot joins, to measure what it holds with no
 * bots; the [duration] starts after it.
 * @property settleAfter how long the server runs on after the last bot has quit, to see whether it gave back what the
 * visits took.
 * @property stay about how long a bot stays in the chat before it leaves and, after a while, comes back, or infinite if
 * the bots stay to the end. A stay varies from half to one and a half times this.
 * @property away about how long a bot that has left stays away before it joins again, varying in the same way.
 * @property serverLostGrace how long the server keeps a user whose connection was lost, which is the argument of
 * `sshc.kexe` and 30 s unless given: a bot that crashed is away at least that long, as its nick is taken until then.
 * @property abrupt the share of the leaves that are a crash or a reset instead of a quit, to see that the server
 * frees what such a connection held.
 * @property minGap the shortest pause between two messages in the room.
 * @property maxGap the longest pause between two messages in the room.
 * @property seed what the random choices derive from, so that a run can be repeated.
 * @property maxPresent the most bots present at once in the crowd scenario, which plans its visits to stay within it.
 * @property privateShare the share of the users who talk only privately, in pairs, and never in the room.
 * @property notes the share of an occasional user's messages that is a note instead: a private message to one of
 * the private users, after which the sender goes back to the room. Needs private users to write to.
 */
internal data class LoadConfig(
    val users: Int = DEFAULT_USERS,
    val duration: Duration = 20.minutes,
    val joinWindow: Duration = 2.minutes,
    val minGap: Duration = 1.seconds,
    val maxGap: Duration = 5.seconds,
    val seed: Int = 1,
    val privateShare: Double = 0.0,
    val notes: Double = 0.0,
    val settleBefore: Duration = 2.minutes,
    val settleAfter: Duration = 2.minutes,
    val stay: Duration = Duration.INFINITE,
    val away: Duration = 30.seconds,
    val abrupt: Double = 0.0,
    val serverLostGrace: Duration = 30.seconds,
    val maxPresent: Int = DEFAULT_MAX_PRESENT,
) {
    init {
        require(users in MIN_USERS..MAX_USERS) { "users must be between $MIN_USERS and $MAX_USERS, got $users" }
        require(duration.isPositive()) { "the duration must be positive, got $duration" }
        require(!joinWindow.isNegative() && joinWindow < duration) { "the join window must fit in the duration, got $joinWindow" }
        require(!settleBefore.isNegative() && !settleAfter.isNegative()) { "the waits must not be negative, got $settleBefore and $settleAfter" }
        require(stay.isPositive() && away.isPositive()) { "the stay and the time away must be positive, got $stay and $away" }
        require(!serverLostGrace.isNegative()) { "the server's grace must not be negative, got $serverLostGrace" }
        require(maxPresent >= 1) { "the most present must be at least 1, got $maxPresent" }
        require(abrupt in 0.0..1.0) { "the share of abrupt leaves must be between 0 and 1, got $abrupt" }
        require(privateShare in 0.0..1.0) { "the share of private users must be between 0 and 1, got $privateShare" }
        require(notes in 0.0..1.0) { "the share of notes must be between 0 and 1, got $notes" }
        require(notes == 0.0 || privates > 0) { "notes need private users to write to: raise the share of private users" }
        require(minGap.isPositive() && maxGap >= minGap) { "the gaps must be positive and in order, got $minGap - $maxGap" }
        require(busiestUserMessagesPerSecond <= MESSAGES_PER_SECOND) {
            "a talker would send $busiestUserMessagesPerSecond messages/s, above the server's limit of $MESSAGES_PER_SECOND"
        }
    }

    /** How many bots talk a lot. */
    val talkers: Int get() = (users * TALKER_SHARE_OF_USERS).roundToInt().coerceAtLeast(1)

    /** How many bots talk only privately, in pairs: an even number, so that none is left without a partner. */
    val privates: Int get() = (users * privateShare).roundToInt().coerceAtMost(users - talkers) / 2 * 2

    /** How many bots only read. */
    val readers: Int get() = (users * READER_SHARE_OF_USERS).roundToInt().coerceAtMost(users - talkers - privates)

    /** How many bots talk now and then. */
    val occasionals: Int get() = users - talkers - readers - privates

    /**
     * The server's connection limit for this run: the bots, room for the people who join, and, if the bots come and
     * go, a quarter more, as the server counts a connection that was ended until it has noticed.
     */
    val maxConnections: Int get() = users + SPARE_CONNECTIONS + if (stay.isFinite()) users / COMING_AND_GOING_SLACK_DIVISOR else 0

    /** Messages per second in the room, on average. */
    val messagesPerSecond: Double get() = 1 / ((minGap + maxGap) / 2).toDouble(DurationUnit.SECONDS)

    private val firstPrivate: Int get() = users - privates

    /** The bot that [bot] talks to, if it talks privately: the private bots are the last ones, in pairs; else null. */
    fun partnerOf(bot: Int): Int? =
        if (bot < firstPrivate) null else firstPrivate + ((bot - firstPrivate) xor 1)

    /** What the bot numbered [bot] does in the room. */
    fun roleOf(bot: Int): Role = when {
        bot < talkers -> Role.TALKER
        bot < talkers + occasionals -> Role.OCCASIONAL
        bot < talkers + occasionals + readers -> Role.READER
        else -> Role.PRIVATE
    }

    /** The address the bot numbered [bot] connects from. */
    fun sourceOf(bot: Int): String = "$LOOPBACK_PREFIX${FIRST_BOT_HOST + bot / BOTS_PER_SOURCE}"

    private val busiestUserMessagesPerSecond: Double
        get() = messagesPerSecond * maxOf(
            TALKER_MESSAGE_SHARE / talkers,
            // The private users write as often as the occasional ones.
            if (occasionals + privates > 0) (1 - TALKER_MESSAGE_SHARE) / (occasionals + privates) else 0.0,
        )

    companion object {
        const val DEFAULT_USERS = 20
        const val DEFAULT_MAX_PRESENT = 150
        const val BOTS_PER_SOURCE = 16
        const val MIN_USERS = 2
        const val MAX_USERS = BOTS_PER_SOURCE * (LAST_LOOPBACK_HOST - FIRST_BOT_HOST + 1)
    }
}
