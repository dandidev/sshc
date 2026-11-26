package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshApiEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds

// How much later than a login's limit or a graceful close's grace the wait ends: so that the time has surely passed
// when the loop looks, and times this close to one another are dealt with in one wake.
internal val WAKE_SLACK = 250.milliseconds

private val ALMOST_A_MILLISECOND = 999_999.nanoseconds

/**
 * The libssh server, joining the [SshAcceptor], the shared [Poller], the [LoginHandler] and the [ClientHandler]: it
 * holds the connection limit, which counts both their clients, and decides how long to wait. It accepts one client a
 * round: more waiting keep the socket readable. It frees in order: the logins, the watched fds, the event, then the
 * bind. Reactor thread only.
 */
internal open class LibSshServer {
    private lateinit var poller: Poller
    private lateinit var acceptor: SshAcceptor
    private lateinit var logins: LoginHandler
    private lateinit var clients: ClientHandler
    private lateinit var clock: () -> Duration
    private var maxConnections = 0
    private val watchedFds = mutableListOf<Int>()

    /** Starts listening; returns false if the server can't run. */
    open fun start(
        port: String,
        hostkey: String,
        maxConnections: Int,
        wakeFd: Int,
        clock: () -> Duration,
    ): Boolean {
        this.maxConnections = maxConnections
        this.clock = clock
        poller = Poller()
        acceptor = SshAcceptor(port, hostkey, poller)
        logins = LoginHandler(clock)
        clients = ClientHandler(clock)
        if (!acceptor.tryStartListening()) {
            stop()
            return false
        }
        watch(acceptor.fd)
        watch(wakeFd)
        return true
    }

    /** Sends what waits to go out, waits for at most [timeout], and returns what happened. */
    open fun awaitEvents(timeout: Duration): List<SshApiEvent> {
        clients.flush()
        poller.waitForEvents(shortenedTimeoutMs(timeoutMsOf(timeout)))
        admitNewClient()
        logins.step { login, ready -> clients.add(login, ready) }
        // A session libssh failed while polling gives no callback, so each client is asked here, after the poll.
        return clients.takeEvents()
    }

    /** Adds [bytes] to the output of [client], if it is still open. */
    open fun send(client: ClientId, bytes: ByteArray) = clients.send(client, bytes)

    /** Ends the connection of [client] the way it expects, if it is still open. */
    open fun closeGracefully(client: ClientId, exitStatus: Int) = clients.closeGracefully(client, exitStatus)

    /** Closes [client] at once, if it is still open. */
    open fun closeNow(client: ClientId, exitStatus: Int? = null) = clients.closeNow(client, exitStatus)

    /** Closes the logins in progress and stops listening; every client must have been closed before. */
    open fun stop() {
        logins.close()
        watchedFds.forEach(poller::removeFd)
        poller.close()
        acceptor.close()
    }

    private fun watch(fd: Int) {
        poller.addFd(fd)
        watchedFds += fd
    }

    private fun admitNewClient() {
        val session = acceptSessionOrNull() ?: return
        if (logins.count + clients.count >= maxConnections) logins.reject(session) else logins.start(session)
    }

    /** Returns the next client waiting to be accepted, or null; open so that a test can bring clients of its own. */
    open fun acceptSessionOrNull(): SshSession? = acceptor.acceptSessionOrNull()

    /**
     * Returns [timeoutMs] shortened so that the wait ends [WAKE_SLACK] after the earliest time a login or a client
     * runs out, 0 if a login has more to do at once or a client has something to report.
     */
    fun shortenedTimeoutMs(timeoutMs: Int): Int {
        if (logins.hasMoreWork || clients.hasEvents) return 0
        val deadline = (logins.deadlines + clients.deadlines).minOrNull() ?: return timeoutMs
        val untilDeadline = timeoutMsOf(deadline + WAKE_SLACK - clock())
        return if (timeoutMs == WAIT_WITHOUT_LIMIT) untilDeadline else minOf(timeoutMs, untilDeadline)
    }

    // Rounded up, so that a short wait doesn't become none; 0 for a time that has passed.
    private fun timeoutMsOf(timeout: Duration): Int {
        if (timeout == Duration.INFINITE) return WAIT_WITHOUT_LIMIT
        return (timeout + ALMOST_A_MILLISECOND).inWholeMilliseconds.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    }
}
