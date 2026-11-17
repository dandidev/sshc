package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.ssh.SshServerEvents
import kotlin.time.Duration

/**
 * The connections: the logins in progress, so that the program sees only logged-in clients, and the clients
 * handed over, which it keeps so that it can tell the program when one has ended or runs out of time. It counts
 * every connection until closed, for [maxConnections], and accepts one a round: more waiting keep the socket
 * readable. Reactor thread only.
 */
internal class Connections(
    private val acceptOrNull: () -> SshSession?,
    private val maxConnections: Int,
    private val events: SshServerEvents,
    private val clock: () -> Duration,
) {
    private val pending = mutableListOf<Login>()
    private val handedOver = mutableListOf<LoggedInClient>()

    /** Whether a login has more to do without waiting for its socket. */
    var hasMoreWork = false
        private set

    /** Accepts a client within the limit, advances every login, and returns the finished ones. */
    fun advance(): List<SshClient> {
        admitNewClient()
        val finished = mutableListOf<SshClient>()
        val logins = pending.iterator()
        while (logins.hasNext()) {
            val login = logins.next()
            when (val status = login.advance()) {
                LoginStatus.Pending -> continue
                LoginStatus.Failed -> login.close()
                is LoginStatus.Dropped -> {
                    events.onLoginDropped(login.clientIp, status.reason)
                    login.close()
                }
                is LoginStatus.Ready -> finished += handOver(login, status)
            }
            logins.remove()
        }
        hasMoreWork = pending.any { it.hasMoreWork }
        return finished
    }

    /**
     * The earliest time something here runs out without a signal: a login's time limit or a quit's grace; null if
     * nothing will.
     */
    val nextDeadline: Duration?
        get() = (pending.map(Login::deadline) + handedOver.mapNotNull(LoggedInClient::deadline)).minOrNull()

    /** Signals each handed-over client whose connection has ended, so that the program looks at it. */
    fun signalEndedClients() {
        handedOver.forEach(LoggedInClient::signalIfEnded)
    }

    /** Closes the logins in progress; handed-over clients are the program's to close. */
    fun close() {
        pending.forEach(Login::close)
        pending.clear()
    }

    private fun admitNewClient() {
        val session = acceptOrNull() ?: return
        if (pending.size + handedOver.size >= maxConnections) {
            events.onLoginDropped(session.clientIp, LoginDropReason.TOO_MANY_CONNECTIONS)
            session.close()
            return
        }
        val login = Login(session, events, clock)
        if (login.advance() != LoginStatus.Pending) {
            login.close()
            return
        }
        pending += login
    }

    private fun handOver(login: Login, ready: LoginStatus.Ready): SshClient {
        lateinit var client: LoggedInClient
        client = LoggedInClient(login.session, ready, clock, onClose = { handedOver.remove(client) })
        client.start()
        handedOver += client
        return client
    }
}
