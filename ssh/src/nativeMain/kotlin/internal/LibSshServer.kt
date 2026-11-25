package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.ssh.LoginListener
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
    events: LoginListener,
    wakeAt: (Duration) -> Unit,
) : SshServer {
    private val poller = Poller()
    private val acceptor = SshAcceptor(port, hostkey, poller, events::error)
    private val connections = ConnectionTable(acceptor::acceptSessionOrNull, maxConnections, events, clock, wakeAt)
    private val watchedFds = mutableListOf<Int>()

    /** Starts listening; returns false if the server can't run. */
    fun tryStartListening(): Boolean {
        if (!acceptor.tryStartListening()) return false
        alsoWakeOn(acceptor.fd)
        return true
    }

    override fun waitForEvents(timeoutMs: Int) = poller.waitForEvents(timeoutMs)

    override fun processLogins(): List<ClientConnection> = connections.processLogins()

    override val hasPendingLoginWork: Boolean get() = connections.hasMoreWork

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
