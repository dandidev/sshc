package io.github.dandidev.sshc.load

import kotlin.random.Random
import kotlin.time.Duration

private const val MIN_PRESENT_TO_TALK = 2

/**
 * Decides what happens in the room and when: when each bot joins, how long the room is quiet, and who
 * speaks next.
 *
 * Random pauses and joins keep the load free of a rhythm that would make peaks of its own. The choices
 * come from one seeded [random], so a run with the same seed makes the same choices.
 */
internal class ChatScenario(private val config: LoadConfig, private val random: Random) {
    /** When each bot joins, counted from the start, indexed by bot number. */
    fun joinTimes(): List<Duration> = List(config.users) { config.joinWindow * random.nextDouble() }

    /** The pause before the next message. */
    fun nextGap(): Duration = config.minGap + (config.maxGap - config.minGap) * random.nextDouble()

    /**
     * Who of the [present] bots speaks next: a talker with [TALKER_MESSAGE_SHARE], otherwise an occasional
     * user, and never a reader. Null if fewer than two are present, or none of them speaks.
     */
    fun nextSpeakerOrNull(present: List<Int>): Int? {
        if (present.size < MIN_PRESENT_TO_TALK) return null
        val talkers = present.filter { config.roleOf(it) == Role.TALKER }
        val occasionals = present.filter { config.roleOf(it) == Role.OCCASIONAL }
        val group = when {
            talkers.isEmpty() -> occasionals
            occasionals.isEmpty() -> talkers
            random.nextDouble() < TALKER_MESSAGE_SHARE -> talkers
            else -> occasionals
        }
        return group.randomOrNull(random)
    }
}
