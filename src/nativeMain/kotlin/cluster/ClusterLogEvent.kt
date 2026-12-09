package io.github.dandidev.sshc.cluster

/** What a log line of a node tells of, written as the line's event. */
internal enum class ClusterLogEvent {
    /** The node tells of the cluster it is in: that it joined, what its link or its disk noted, that it is cut off. */
    CLUSTER,
}
