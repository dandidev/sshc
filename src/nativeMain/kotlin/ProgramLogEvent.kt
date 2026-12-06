package io.github.dandidev.sshc

/** What a log line of the program tells of, written as the line's event. */
internal enum class ProgramLogEvent {
    /** The reactor or the server stopped. */
    STOP,

    /** An exception nobody caught ends the process. */
    CRASH,

    /** The node tells of the cluster it is in: that it joined, what its link or its disk noted. */
    CLUSTER,
}
