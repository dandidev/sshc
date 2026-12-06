package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.internal.LibSshServer
import io.github.dandidev.sshc.ssh.internal.SshChannel
import io.github.dandidev.sshc.ssh.internal.SshSession
import kotlin.time.Duration

/**
 * The program's own [LibSshServer] with all that is libssh's, whose sends a test can watch, so that it can choose what
 * happens just before one. Test thread only.
 */
internal class WatchedServer(
    port: String,
    hostkey: String,
    maxConnections: Int,
    wakeFds: List<Int>,
    clock: () -> Duration,
) : LibSshServer(port, hostkey, maxConnections, wakeFds, clock) {
    /** The channels of the clients, in the order their logins opened them. */
    val channels = mutableListOf<WatchedChannel>()

    override fun acceptSessionOrNull(): SshSession? = super.acceptSessionOrNull()?.let(::watched)

    private fun watched(session: SshSession): SshSession = object : SshSession by session {
        override fun acceptChannelOrNull(): SshChannel? =
            session.acceptChannelOrNull()?.let { WatchedChannel(it).also(channels::add) }
    }
}

/** A channel that sends as [channel] does, telling a test before and after. Test thread only. */
internal class WatchedChannel(private val channel: SshChannel) : SshChannel by channel {
    /** What runs before each send. */
    var beforeSend: () -> Unit = {}

    /** What the last send returned, or null if it failed or there was none. */
    var lastSent: Int? = null
        private set

    override fun writeSomeOrNull(bytes: ByteArray): Int? {
        beforeSend()
        return channel.writeSomeOrNull(bytes).also { lastSent = it }
    }
}
