package io.github.dandidev.sshc

/** Why a visit ends, which is why the person leaves the chat: they quit, the server threw them out, or the connection was lost. */
internal sealed interface LeaveReason {
    /** The person asked to go, or their input ended, which is the same. */
    data object Quit : LeaveReason

    /** The server threw the person out, for [reason]. */
    data class Dropped(val reason: DropReason) : LeaveReason

    /** The connection ended with no quit and no drop; [error] is libssh's explanation, or null if it has none. */
    data class Lost(val error: String?) : LeaveReason
}
