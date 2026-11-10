package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginDropReason
import kotlin.time.Clock.System.now as wallClockNow

/**
 * Why the server threw a client out.
 *
 * The rules themselves live where their data is: in [Admission], the logins of the `ssh` module, the
 * names and the flooding of the chat, and [Connection]. This closed list is what makes them one system: every drop is logged the same way,
 * and [userMessage] holds what to tell the client, when there's a channel to tell it on.
 */
internal enum class DropReason(val userMessage: String? = null) {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
    INVALID_NAME("* this name is not allowed, please connect with another one"),
    FLOODING, // the chat tells the user itself
    INPUT_OVERFLOW("* disconnected: too much input"),
    NOT_READING,
}

/** The reason the program logs for a client the `ssh` module dropped during its login. */
internal fun LoginDropReason.toDropReason(): DropReason = when (this) {
    LoginDropReason.LOGIN_TIMEOUT -> DropReason.LOGIN_TIMEOUT
    LoginDropReason.TOO_MANY_AUTH_REQUESTS -> DropReason.TOO_MANY_AUTH_REQUESTS
}

/** Logs that the client at [ip] was thrown out for [reason]. */
internal fun LogQueue.enqueueDrop(ip: String, reason: DropReason) = enqueue("${wallClockNow()};Drop;${reason.name};$ip")
