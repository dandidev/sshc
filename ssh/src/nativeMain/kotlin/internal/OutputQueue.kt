package io.github.dandidev.sshc.ssh.internal

/**
 * The output for one client that waits for room in its window.
 *
 * It exists because a client's window takes only what it has room for: the rest waits here for a later
 * send. Its size is bounded by its [LoggedInClient], which reports an overflow once a client leaves too
 * much of it unread. Reactor thread only.
 */
internal class OutputQueue {
    private var unsent = ByteArray(0)

    /** How many bytes wait to be sent. */
    val unsentBytes: Int get() = unsent.size

    /** Adds [bytes] to the end. It never sends: see [trySendTo]. */
    fun enqueue(bytes: ByteArray) {
        unsent += bytes
    }

    /**
     * Sends as much as [channel]'s window takes, and keeps the rest for a later call. Returns false if the
     * channel failed. Sending runs libssh's poll, which can [enqueue] more while this runs: that goes to the
     * end, and out in the same call if there's room.
     */
    fun trySendTo(channel: SshChannel): Boolean {
        while (unsent.isNotEmpty()) {
            val written = channel.sendSomeOrNull(unsent) ?: return false
            if (written == 0) return true
            unsent = unsent.copyOfRange(written, unsent.size)
        }
        return true
    }
}
