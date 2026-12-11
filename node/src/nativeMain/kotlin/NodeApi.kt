package io.github.dandidev.sshc.node

// The API of the module `node`: the only file that declares anything public.

/** The name of a node of a cluster: a number above 0, the same on every node; [ALONE] is no node of any. */
public value class NodeId(public val number: Long) : Comparable<NodeId> {
    override fun compareTo(other: NodeId): Int = number.compareTo(other.number)

    /** Returns the number, as a node is told of in a log line. */
    override fun toString(): String = number.toString()

    public companion object {
        /** What a program that runs by itself is known as. */
        public val ALONE: NodeId = NodeId(0)
    }
}
