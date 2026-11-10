package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.LeaveReason
import io.github.dandidev.sshc.ssh.LoginDropReason
import kotlin.time.Clock.System.now as wallClockNow

/**
 * Why the server threw a client out, as the log names it.
 *
 * The rules themselves live where their data is: in [Admission], in the logins of the `ssh` module, and
 * in the chat's users. This closed list is what makes them one system in the log: every drop is logged
 * the same way, whichever part decided it. What to tell the client is said where the rule is.
 */
internal enum class DropReason {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
    INVALID_NAME,
    FLOODING,
    INPUT_OVERFLOW,
    NOT_READING,
}

/** The reason the program logs for a client the `ssh` module dropped during its login. */
internal fun LoginDropReason.toDropReason(): DropReason = when (this) {
    LoginDropReason.LOGIN_TIMEOUT -> DropReason.LOGIN_TIMEOUT
    LoginDropReason.TOO_MANY_AUTH_REQUESTS -> DropReason.TOO_MANY_AUTH_REQUESTS
}

/** The reason the program logs for a user who left, or null if they went on their own. */
internal fun LeaveReason.toDropReasonOrNull(): DropReason? = when (this) {
    LeaveReason.QUIT, LeaveReason.CONNECTION_LOST -> null
    LeaveReason.INVALID_NAME -> DropReason.INVALID_NAME
    LeaveReason.FLOODING -> DropReason.FLOODING
    LeaveReason.INPUT_OVERFLOW -> DropReason.INPUT_OVERFLOW
    LeaveReason.NOT_READING -> DropReason.NOT_READING
}

/** Logs that the client at [ip] was thrown out for [reason]. */
internal fun LogQueue.enqueueDrop(ip: String, reason: DropReason) = enqueue("${wallClockNow()};Drop;${reason.name};$ip")
