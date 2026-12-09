package io.github.dandidev.sshc

/** Why the program is asked to stop, as the event loop is told. */
internal sealed interface StopRequest {
    /** A shutdown was asked for: the users are seen off and the program ends well. */
    data object Shutdown : StopRequest

    /** The club is lost: the users are told so, and the program ends with [exitStatus]. */
    data class Lost(val exitStatus: Int) : StopRequest
}
