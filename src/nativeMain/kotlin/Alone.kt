package io.github.dandidev.sshc

import io.github.dandidev.sshc.club.Club
import kotlin.time.Duration

/** The [ClubBase] of a program that runs by itself: a club in memory that applies every command at once, with nothing to do between the events. */
internal class Alone : ClubBase {
    override val club: Club = Club()
    override val node: Long = 0L
    override val wakeFds: List<Int> = emptyList()

    override fun stopRequestOrNull(): StopRequest? = null

    override fun timeUntilDue(): Duration = Duration.INFINITE

    override fun advance() = Unit

    override fun close() = Unit
}
