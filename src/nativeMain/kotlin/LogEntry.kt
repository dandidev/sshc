package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.ssh.AuthResult
import io.github.dandidev.sshc.ssh.LoginEnd
import io.github.dandidev.sshc.ssh.RawUsername
import io.github.dandidev.sshc.ssh.RefusedRequest

/** What can go into the server's log, as a closed list; [Log] is the one place that turns an entry into a line. */
internal sealed interface LogEntry {
    /**
     * A person asked to come in as [sshUsername] with the key [fingerprint], from [clientAddress], and the chat
     * answered with [admission]. [connection] numbers the connection, and ties to it what is logged later of the same
     * person.
     */
    data class Connected(
        val connection: Long,
        val sshUsername: RawUsername,
        val fingerprint: String,
        val clientAddress: String,
        val admission: Admission,
    ) : LogEntry

    /** The person of the connection [connection] left the chat, for [reason]. */
    data class Left(val connection: Long, val reason: LeaveReason) : LogEntry

    /**
     * The client at [clientAddress] asked during its login to authenticate as [sshUsername] and was answered with
     * [result]; [keyFingerprint] is the key's once its signature is verified, otherwise null.
     */
    data class Auth(
        val clientAddress: String,
        val sshUsername: RawUsername,
        val keyFingerprint: String?,
        val result: AuthResult,
    ) : LogEntry

    /** The client at [clientAddress], authenticated as [sshUsername] with [keyFingerprint], was refused [request]. */
    data class RequestRefused(
        val clientAddress: String,
        val sshUsername: RawUsername,
        val keyFingerprint: String,
        val request: RefusedRequest,
    ) : LogEntry

    /** The login of the client at [clientAddress] ended at [end] without a rule broken, with [error] if one was given. */
    data class LoginFailed(val clientAddress: String, val end: LoginEnd, val error: String?) : LogEntry

    /** The client at [clientAddress] was thrown out during its login, for [reason], before it asked to come in. */
    data class LoginDropped(val clientAddress: String, val reason: DropReason) : LogEntry

    /** The person of the connection [connection], called [oldNick], asked to be called [nick], with [result]. */
    data class NickChange(val connection: Long, val oldNick: String, val nick: String, val result: NickChangeResult) : LogEntry

    /** Something that has no entry of its own, such as the server starting or stopping, told in [text]. */
    data class Note(val text: String) : LogEntry
}

/** What the chat made of a request to change a nick: it changed, someone else has it, or it is no nick as it is. */
internal enum class NickChangeResult {
    CHANGED,
    NICK_TAKEN,
    NICK_NOT_ALLOWED,
}
