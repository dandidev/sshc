package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.ClientChannel

/**
 * The output for one client that waits for room in its window.
 *
 * It exists so the chat and the connection can share it without knowing each other: the chat only
 * enqueues, and the connection sends. Its size is bounded by the connection, which drops a client
 * that leaves too much of it unread. Reactor thread only.
 */
internal class OutputQueue {
    private var unsent = ByteArray(0)

    /** How many bytes wait to be sent. */
    val unsentBytes: Int get() = unsent.size

    /** Adds [text] to the end. It never sends: see [trySendTo]. */
    fun enqueue(text: String) {
        unsent += text.encodeToByteArray()
    }

    /**
     * Sends as much as [channel]'s window takes, and keeps the rest for a later call. Returns false if the
     * channel failed. Sending runs libssh's poll, which can [enqueue] more while this runs: that goes to the
     * end, and out in the same call if there's room.
     */
    fun trySendTo(channel: ClientChannel): Boolean {
        while (unsent.isNotEmpty()) {
            val written = channel.sendSomeOrNull(unsent) ?: return false
            if (written == 0) return true
            unsent = unsent.copyOfRange(written, unsent.size)
        }
        return true
    }
}
