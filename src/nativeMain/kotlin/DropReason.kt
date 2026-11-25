package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginRejection

/** The reason the server threw a client out, as the log names it, whichever part decided it. */
internal enum class DropReason {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
    FLOODING,
    INPUT_OVERFLOW,
    NOT_READING,
}

/** Returns the reason the program logs for a client dropped during its login. */
internal fun LoginRejection.toDropReason(): DropReason = when (this) {
    LoginRejection.TOO_MANY_CONNECTIONS -> DropReason.TOO_MANY_CONNECTIONS
    LoginRejection.LOGIN_TIMEOUT -> DropReason.LOGIN_TIMEOUT
    LoginRejection.TOO_MANY_AUTH_REQUESTS -> DropReason.TOO_MANY_AUTH_REQUESTS
}
