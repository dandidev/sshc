package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginDropReason
import kotlin.time.Clock.System.now as wallClockNow

/** The reason the server threw a client out, as the log names it, whichever part decided it. */
internal enum class DropReason {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
    INVALID_NAME,
    NAME_TAKEN,
    ALREADY_LOGGED_IN,
    FLOODING,
    INPUT_OVERFLOW,
    NOT_READING,
}

/** Returns the reason the program logs for a client dropped during its login. */
internal fun LoginDropReason.toDropReason(): DropReason = when (this) {
    LoginDropReason.TOO_MANY_CONNECTIONS -> DropReason.TOO_MANY_CONNECTIONS
    LoginDropReason.LOGIN_TIMEOUT -> DropReason.LOGIN_TIMEOUT
    LoginDropReason.TOO_MANY_AUTH_REQUESTS -> DropReason.TOO_MANY_AUTH_REQUESTS
}

/** Enqueues the `Drop` line for the client at [ip]. */
internal fun LogQueue.enqueueDrop(ip: String, reason: DropReason) = enqueue("${wallClockNow()};Drop;${reason.name};$ip")
