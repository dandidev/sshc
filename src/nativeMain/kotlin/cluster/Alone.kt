package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.Club
import kotlin.time.Duration

/** The [Cluster] of a program that runs by itself: a club in memory that applies every command at once, with nothing to do between the events. */
internal class Alone : Cluster {
    override val club: Club = Club()
    override val node: Long = 0L
    override val isCutOff: Boolean = false
    override val wakeFds: List<Int> = emptyList()

    override fun advance() = Unit

    override fun timeUntilDue(): Duration = Duration.INFINITE

    override fun close() = Unit
}
