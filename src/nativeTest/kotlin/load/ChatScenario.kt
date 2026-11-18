package io.github.dandidev.sshc.load

import kotlin.random.Random
import kotlin.time.Duration

private const val MIN_PRESENT_TO_TALK = 2

// The server lets a user belong to this many private rooms (MAX_PRIVATE_ROOMS_PER_USER in chat, which the program
// can't see), and each note to someone new opens one.
private const val MAX_NOTE_PARTNERS = 10

/**
 * Decides what happens in the room and when: when each bot joins, how long the room is quiet, and who
 * speaks next.
 *
 * Random pauses and joins keep the load free of a rhythm that would make peaks of its own. The choices
 * come from one seeded [random], so a run with the same seed makes the same choices.
 */
internal class ChatScenario(private val config: LoadConfig, private val random: Random) {
    /** When each bot joins, counted from the start of the run, after the wait before, indexed by bot number. */
    fun joinTimes(): List<Duration> = List(config.users) { config.settleBefore + config.joinWindow * random.nextDouble() }

    /** The pause before the next message. */
    fun nextGap(): Duration = config.minGap + (config.maxGap - config.minGap) * random.nextDouble()

    /** Whether the next message of an occasional user is a note; never when the run has no notes. */
    fun isNextNote(): Boolean = config.notes > 0 && random.nextDouble() < config.notes

    /**
     * Which of the [present] private users a note goes to, or null if none is present. Someone who has written to
     * [writtenTo] as many users as the server's limit of rooms allows writes only to those again.
     */
    fun noteTargetOrNull(present: List<Int>, writtenTo: Set<Int>): Int? {
        val privates = present.filter { config.roleOf(it) == Role.PRIVATE }
        val candidates = if (writtenTo.size >= MAX_NOTE_PARTNERS) privates.filter { it in writtenTo } else privates
        return candidates.randomOrNull(random)
    }

    /**
     * Who of the [present] bots speaks next: a talker with [TALKER_MESSAGE_SHARE], otherwise an occasional or
     * private user, and never a reader. A private user speaks only while its partner is present too. Only those
     * for whom [canSpeak] holds are drawn, such as those who haven't written too lately for the server's limit.
     * Null if fewer than two are present, or none of them speaks.
     */
    fun nextSpeakerOrNull(present: List<Int>, canSpeak: (Int) -> Boolean = { true }): Int? {
        if (present.size < MIN_PRESENT_TO_TALK) return null
        val talkers = present.filter { config.roleOf(it) == Role.TALKER && canSpeak(it) }
        val others = present.filter {
            canSpeak(it) &&
                (config.roleOf(it) == Role.OCCASIONAL || (config.roleOf(it) == Role.PRIVATE && config.partnerOf(it) in present))
        }
        val group = when {
            talkers.isEmpty() -> others
            others.isEmpty() -> talkers
            random.nextDouble() < TALKER_MESSAGE_SHARE -> talkers
            else -> others
        }
        return group.randomOrNull(random)
    }
}
