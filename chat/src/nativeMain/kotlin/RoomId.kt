package io.github.dandidev.sshc.chat

/** The name of a room: `#main`, or a private room named by the keys of its two people, so a new nick doesn't break it. */
public sealed interface RoomId {
    /** The room everyone joins. */
    public data object Main : RoomId

    /** The private room of the people with the keys [first] and [second], in sorted order. */
    @ConsistentCopyVisibility
    public data class Private internal constructor(val first: String, val second: String) : RoomId {
        /** Returns whether the person with the key [fingerprint] is one of the two. */
        internal fun includes(fingerprint: String): Boolean = fingerprint == first || fingerprint == second

        /** Returns the key of the one of the two who doesn't have [fingerprint]. */
        internal fun otherThan(fingerprint: String): String = if (fingerprint == first) second else first
    }

    public companion object {
        /** Returns the private room of the keys [a] and [b], the same in either order. */
        public fun between(a: String, b: String): Private = if (a <= b) Private(a, b) else Private(b, a)
    }
}
