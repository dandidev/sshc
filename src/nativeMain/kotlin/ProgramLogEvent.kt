package io.github.dandidev.sshc

/** What a log line of the program tells of, written as the line's event. */
internal enum class ProgramLogEvent {
    /** A person asked to come in, and the chat answered. */
    JOIN,

    /** A person asked for another nick. */
    NICK,

    /** A person who was in left the chat. */
    LEAVE,

    /** The reactor or the server stopped. */
    STOP,

    /** An exception nobody caught ends the process. */
    CRASH,
}
