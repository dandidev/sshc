package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.Club
import kotlin.time.Duration

/**
 * What the program runs the club on: a [club] that the house gives its commands to, as the machine number [node] of
 * the cluster, and the round that the club needs besides the SSH events. The event loop only calls it; whether the
 * club is alone or one of several nodes is decided where the program starts. Reactor thread only.
 */
internal interface Cluster {
    /** The club the house is of. */
    val club: Club

    /** The machine number the club knows this node as: 0 when the program runs alone. */
    val node: Long

    /**
     * Whether this node has been without a leader for so long that it takes itself for cut off: the program then
     * stops, and whatever runs it starts it again, which removes its people everywhere.
     */
    val isCutOff: Boolean

    /** The descriptors that wake the wait of the reactor when the cluster has something to do. */
    val wakeFds: List<Int>

    /** Does what is due: reads what arrived, lets the cluster decide, and sends what it has to. */
    fun advance()

    /** Returns how long it is until [advance] has something to do, or [Duration.INFINITE]. */
    fun timeUntilDue(): Duration

    /** Frees what the cluster holds, as the server stops. */
    fun close()
}
