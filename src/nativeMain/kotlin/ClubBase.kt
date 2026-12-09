package io.github.dandidev.sshc

import io.github.dandidev.sshc.club.Club

/**
 * What the program runs on: a [club] that the house gives its commands to, as the machine number [node] of the
 * cluster, and the [Beat] that the club needs besides the SSH events. Reactor thread only.
 */
internal interface ClubBase : Beat {
    /** The club the house is of. */
    val club: Club

    /** The machine number the club knows this node as: 0 when the program runs alone. */
    val node: Long

    /** The descriptors that wake the wait of the reactor when the beat has something to do. */
    val wakeFds: List<Int>

    /** Returns the stop the club asks for, or null if it asks for none; asked of it after each round. */
    fun stopRequestOrNull(): StopRequest?
}
