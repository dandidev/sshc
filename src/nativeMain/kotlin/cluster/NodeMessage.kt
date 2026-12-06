package io.github.dandidev.sshc.cluster

// What goes over the link between two nodes: one byte that says which of the two kinds, then the bytes of it.

/** The two kinds of what one node sends another. */
internal enum class NodeMessageKind(val tag: Int) {
    /** A message of Raft's own, for the module that decides. */
    RAFT(1),

    /** A command that a follower passes on to the leader, which is to put it in the log. */
    COMMAND(2),
}

/** Returns [bytes] as a message of [kind] for the link. */
internal fun nodeMessage(kind: NodeMessageKind, bytes: ByteArray): ByteArray = byteArrayOf(kind.tag.toByte()) + bytes

/** Returns the kind of the message [bytes] and what it holds, or null if it is none. */
internal fun readNodeMessage(bytes: ByteArray): Pair<NodeMessageKind, ByteArray>? {
    if (bytes.isEmpty()) return null
    val kind = NodeMessageKind.entries.firstOrNull { it.tag == bytes[0].toInt() } ?: return null
    return kind to bytes.copyOfRange(1, bytes.size)
}
