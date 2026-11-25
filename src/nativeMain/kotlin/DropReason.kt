package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginRejection

/** The reason the server threw a client out, with the [words] the log says it in, whichever part decided it. */
internal enum class DropReason(val words: String) {
    TOO_MANY_CONNECTIONS("too many connections"),
    LOGIN_TIMEOUT("login timeout"),
    TOO_MANY_AUTH_REQUESTS("too many auth requests"),
    FLOODING("flooding"),
    INPUT_OVERFLOW("too much input"),
    NOT_READING("not reading"),
}

/** Returns the reason the program logs for a client dropped during its login. */
internal fun LoginRejection.toDropReason(): DropReason = when (this) {
    LoginRejection.TOO_MANY_CONNECTIONS -> DropReason.TOO_MANY_CONNECTIONS
    LoginRejection.LOGIN_TIMEOUT -> DropReason.LOGIN_TIMEOUT
    LoginRejection.TOO_MANY_AUTH_REQUESTS -> DropReason.TOO_MANY_AUTH_REQUESTS
}
