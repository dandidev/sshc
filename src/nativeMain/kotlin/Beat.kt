package io.github.dandidev.sshc

import kotlin.time.Duration

/**
 * What the club needs between the SSH events: the round the event loop has done when something is due. Whether the
 * club is alone or one of several nodes is decided where the program starts. Reactor thread only.
 */
internal interface Beat {
    /** Returns how long it is until [advance] has something to do, or [Duration.INFINITE]. */
    fun timeUntilDue(): Duration

    /** Does what is due: reads what arrived, lets the club decide, and sends what it has to. */
    fun advance()

    /** Returns the stop the club asks for, or null if it asks for none; asked of it after each round, once what arrived is done. */
    fun stopRequestOrNull(): StopRequest?

    /** Frees what the beat holds, as the server stops. */
    fun close()
}
