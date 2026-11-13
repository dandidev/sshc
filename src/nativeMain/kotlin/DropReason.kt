package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginDropReason
import kotlin.time.Clock.System.now as wallClockNow

/** Why the server threw a client out, as the log names it, whichever part decided it. */
internal enum class DropReason {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
    INVALID_NAME,
    FLOODING,
    INPUT_OVERFLOW,
    NOT_READING,
}

/** For a client dropped during its login. */
internal fun LoginDropReason.toDropReason(): DropReason = when (this) {
    LoginDropReason.TOO_MANY_CONNECTIONS -> DropReason.TOO_MANY_CONNECTIONS
    LoginDropReason.LOGIN_TIMEOUT -> DropReason.LOGIN_TIMEOUT
    LoginDropReason.TOO_MANY_AUTH_REQUESTS -> DropReason.TOO_MANY_AUTH_REQUESTS
}

/** One `Drop` line. */
internal fun LogQueue.enqueueDrop(ip: String, reason: DropReason) = enqueue("${wallClockNow()};Drop;${reason.name};$ip")
