package io.github.dandidev.sshc.visitlog

/** What a log line about a visit tells of, written as the line's event. */
internal enum class VisitLogEvent {
    /** A person asked to come in, and the club answered. */
    JOIN,

    /** A person asked for another nick. */
    NICK,

    /** A person who was in left the club. */
    LEAVE,
}
