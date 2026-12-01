package io.github.dandidev.sshc.visitlog

/** Why a visit ends: the person quit, the server threw them out, the connection was lost, or the server stops. */
internal sealed interface LeaveReason {
    /** The person asked to go, or their input ended, which is the same. */
    data object Quit : LeaveReason

    /** The server threw the person out, for [reason]. */
    data class Dropped(val reason: DropReason) : LeaveReason

    /** The connection ended with no quit and no drop; [error] is libssh's explanation, or null if it has none. */
    data class Lost(val error: String?) : LeaveReason

    /** The server stops with the visit still going, and the chat ends with it. */
    data object Shutdown : LeaveReason
}
