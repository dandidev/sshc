package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.SshEvent
import io.github.dandidev.sshc.ssh.SshServer
import kotlin.time.Duration

/**
 * The libssh [SshServer], joining the [SshAcceptor], the shared [Poller] and the [ConnectionTable]. It frees them
 * in order: the logins, the watched fds, the event, then the bind.
 */
internal class LibSshServer(
    port: String,
    hostkey: String,
    maxConnections: Int,
    clock: () -> Duration,
) : SshServer {
    private val poller = Poller()
    private val acceptor = SshAcceptor(port, hostkey, poller)
    private val connections = ConnectionTable(acceptor::acceptSessionOrNull, maxConnections, clock)
    private val watchedFds = mutableListOf<Int>()

    /** Starts listening; returns false if the server can't run. */
    fun tryStartListening(): Boolean {
        if (!acceptor.tryStartListening()) return false
        alsoWakeOn(acceptor.fd)
        return true
    }

    override fun awaitEvents(timeoutMs: Int): List<SshEvent> {
        connections.flush()
        poller.waitForEvents(connections.shortenedTimeoutMs(timeoutMs))
        return connections.takeEvents()
    }

    override fun alsoWakeOn(fd: Int) {
        poller.addFd(fd)
        watchedFds += fd
    }

    override fun stop() {
        connections.close()
        watchedFds.forEach(poller::removeFd)
        poller.close()
        acceptor.close()
    }
}
