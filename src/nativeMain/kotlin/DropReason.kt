package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginDropReason
import kotlin.time.Clock.System.now as wallClockNow

/**
 * Why the server threw a client out, as the log names it.
 *
 * The rules themselves live where their data is: in the `ssh` module's connections and logins, in the
 * chat's names, in the [FloodGuard], and in [ClientSession]. This closed list is what makes them one system
 * in the log: every drop is logged the same way, whichever part decided it.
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
    LoginDropReason.TOO_MANY_CONNECTIONS -> DropReason.TOO_MANY_CONNECTIONS
    LoginDropReason.LOGIN_TIMEOUT -> DropReason.LOGIN_TIMEOUT
    LoginDropReason.TOO_MANY_AUTH_REQUESTS -> DropReason.TOO_MANY_AUTH_REQUESTS
}

/** Logs that the client at [ip] was thrown out for [reason]. */
internal fun LogQueue.enqueueDrop(ip: String, reason: DropReason) = enqueue("${wallClockNow()};Drop;${reason.name};$ip")
