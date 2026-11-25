package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.ssh.LoginListener
import kotlin.time.Duration

/**
 * The libssh [SshServer], joining the [SshListener], the shared [ActivityWatcher] and the [Connections]. It frees them
 * in order: the logins, the watched fds, the event, then the bind.
 */
internal class LibSshServer(
    port: String,
    hostkey: String,
    maxConnections: Int,
    clock: () -> Duration,
    events: LoginListener,
    wakeAt: (Duration) -> Unit,
) : SshServer {
    private val watcher = ActivityWatcher()
    private val listener = SshListener(port, hostkey, watcher, events::error)
    private val connections = Connections(listener::acceptOrNull, maxConnections, events, clock, wakeAt)
    private val watchedFds = mutableListOf<Int>()

    /** Starts listening; returns false if the server can't run. */
    fun tryListen(): Boolean {
        if (!listener.tryListen()) return false
        watchFd(listener.fd)
        return true
    }

    override fun waitForEvents(timeoutMs: Int) = watcher.waitForEvents(timeoutMs)

    override fun processLogins(): List<ClientConnection> = connections.advance()

    override val hasPendingLoginWork: Boolean get() = connections.hasMoreWork

    override fun alsoWakeOn(fd: Int) = watchFd(fd)

    override fun stop() {
        connections.close()
        watchedFds.forEach(watcher::unwatch)
        watcher.close()
        listener.close()
    }

    private fun watchFd(fd: Int) {
        watcher.watch(fd)
        watchedFds += fd
    }
}
