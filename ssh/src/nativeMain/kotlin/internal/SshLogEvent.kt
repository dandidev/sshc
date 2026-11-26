package io.github.dandidev.sshc.ssh.internal

/** What an `ssh` log line tells of, written as the line's event. */
internal enum class SshLogEvent {
    /** The server starts to listen, or can't. */
    LISTEN,

    /** A waiting connection couldn't be accepted. */
    ACCEPT,

    /** A client asked to authenticate. */
    AUTH,

    /** An authenticated client asked for something that is refused. */
    REQUEST,

    /** A login ended without handing over a client. */
    LOGIN,
}
