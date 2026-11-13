package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.ssh.SshServerEvents
import kotlin.time.Duration

/**
 * The libssh [SshServer], joining the [SshListener], the shared [ActivityWatcher] and the [Logins]. It frees them
 * in order: the logins, the watched fds, the event, then the bind.
 */
internal class LibSshServer(
    port: String,
    hostkey: String,
    maxConnections: Int,
    clock: () -> Duration,
    events: SshServerEvents,
) : SshServer {
    private val watcher = ActivityWatcher()
    private val listener = SshListener(port, hostkey, watcher, events::onError)
    private val logins = Logins(listener::acceptOrNull, maxConnections, events, clock)
    private val watchedFds = mutableListOf<Int>()

    /** Starts listening; returns false if the server can't run. */
    fun tryListen(): Boolean {
        if (!listener.tryListen()) return false
        watchFd(listener.fd)
        return true
    }

    override fun waitForActivity(timeoutMs: Int) = watcher.waitForActivity(timeoutMs)

    override fun advanceLogins(): List<SshClient> = logins.advance()

    override val hasMoreLoginWork: Boolean get() = logins.hasMoreWork

    override fun wakeWhenReadable(fd: Int) = watchFd(fd)

    override fun close() {
        logins.close()
        watchedFds.forEach(watcher::unwatch)
        watcher.close()
        listener.close()
    }

    private fun watchFd(fd: Int) {
        watcher.watch(fd)
        watchedFds += fd
    }
}
