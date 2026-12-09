package io.github.dandidev.sshc

/** What a log line of the program tells of, written as the line's event. */
internal enum class ProgramLogEvent {
    /** The reactor or the server stopped. */
    STOP,

    /** An exception nobody caught ends the process. */
    CRASH,
}
