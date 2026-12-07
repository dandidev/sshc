package io.github.dandidev.sshc.load.config

import kotlin.math.roundToInt

private const val TALKER_SHARE_OF_USERS = 0.15
private const val READER_SHARE_OF_USERS = 0.25

/** What a simulated user does in the room. */
internal enum class Role { TALKER, OCCASIONAL, READER }

/**
 * How [users] bots share the roles, as in a real room: a few talk a lot, most now and then, and some only read. The
 * bots are numbered talkers first, then the occasional ones, then the readers.
 */
internal class RoleMix(users: Int) {
    /** The number of bots that talk a lot, at least one. */
    val talkers: Int = (users * TALKER_SHARE_OF_USERS).roundToInt().coerceAtLeast(1)

    /** The number of bots that only read. */
    val readers: Int = (users * READER_SHARE_OF_USERS).roundToInt().coerceAtMost(users - talkers)

    /** The number of bots that talk now and then. */
    val occasionals: Int = users - talkers - readers

    /** Returns what the bot numbered [bot] does in the room. */
    fun roleOf(bot: Int): Role = when {
        bot < talkers -> Role.TALKER
        bot < talkers + occasionals -> Role.OCCASIONAL
        else -> Role.READER
    }
}
