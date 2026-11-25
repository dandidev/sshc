package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission

/** What can go into the server's log, as a closed list; [Log] is the one place that turns an entry into a line. */
internal sealed interface LogEntry {
    /**
     * A person asked to come in as [sshUsername] with the key [fingerprint], from [ipAddress], and the chat answered with
     * [admission]. [connection] numbers the connection, and ties to it what is logged later of the same person.
     */
    data class Connected(
        val connection: Long,
        val sshUsername: String,
        val fingerprint: String,
        val ipAddress: String,
        val admission: Admission,
    ) : LogEntry

    /** The person of the connection [connection] left the chat, for [reason]. */
    data class Left(val connection: Long, val reason: LeaveReason) : LogEntry

    /** The client at [ipAddress] was thrown out during its login, for [reason], before it asked to come in. */
    data class LoginDropped(val ipAddress: String, val reason: DropReason) : LogEntry

    /** Something that has no entry of its own, such as the server starting or stopping, told in [text]. */
    data class Note(val text: String) : LogEntry
}
