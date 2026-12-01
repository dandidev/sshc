package io.github.dandidev.sshc.visit

/** What a log line about a visit tells of, written as the line's event. */
internal enum class VisitLogEvent {
    /** A person asked to come in, and the chat answered. */
    JOIN,

    /** A person who was in left the chat. */
    LEAVE,
}
