package io.github.dandidev.sshc.ssh.internal

/** A client's output waiting for room in its window; its [LoggedInClient] bounds it. Reactor thread only. */
internal class OutputQueue {
    private var unsent = ByteArray(0)

    val unsentBytes: Int get() = unsent.size

    /** Never sends: see [trySendTo]. */
    fun enqueue(bytes: ByteArray) {
        unsent += bytes
    }

    /** False if the channel failed; the poll it runs can [enqueue] more, which goes out too if there's room. */
    fun trySendTo(channel: SshChannel): Boolean {
        while (unsent.isNotEmpty()) {
            val written = channel.sendSomeOrNull(unsent) ?: return false
            if (written == 0) return true
            unsent = unsent.copyOfRange(written, unsent.size)
        }
        return true
    }
}
