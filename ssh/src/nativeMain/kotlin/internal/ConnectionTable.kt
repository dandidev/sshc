package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginRejection
import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.LoginListener
import kotlin.time.Duration

/**
 * The connections: the logins in progress, so that the program sees only logged-in clients, and the clients
 * handed over, which it keeps so that it can tell the program when one has ended or runs out of time. It counts
 * every connection until closed, for [maxConnections], and accepts one a round: more waiting keep the socket
 * readable. Reactor thread only.
 */
internal class ConnectionTable(
    private val acceptSessionOrNull: () -> SshSession?,
    private val maxConnections: Int,
    private val events: LoginListener,
    private val clock: () -> Duration,
    private val wakeAt: (Duration) -> Unit,
) {
    private val pending = mutableListOf<PendingLogin>()
    private val handedOver = mutableListOf<LibSshConnection>()

    /** Whether a login has more to do without waiting for its socket. */
    var hasMoreWork = false
        private set

    /**
     * Signals the clients that have ended, accepts a client within the limit, steps every login, and returns
     * the finished ones.
     */
    fun processLogins(): List<ClientConnection> {
        signalEndedClients()
        admitNewClient()
        val finished = mutableListOf<ClientConnection>()
        val logins = pending.iterator()
        while (logins.hasNext()) {
            val login = logins.next()
            when (val status = login.step()) {
                LoginProgress.InProgress -> continue
                LoginProgress.Failed -> login.close()
                is LoginProgress.Rejected -> {
                    events.loginRejected(login.ipAddress, status.reason)
                    login.close()
                }
                is LoginProgress.Completed -> finished += handOver(login, status)
            }
            logins.remove()
        }
        hasMoreWork = pending.any { it.hasPendingWork }
        return finished
    }

    /** Closes the logins in progress; handed-over clients are the program's to close. */
    fun close() {
        pending.forEach(PendingLogin::close)
        pending.clear()
    }

    private fun admitNewClient() {
        val session = acceptSessionOrNull() ?: return
        if (pending.size + handedOver.size >= maxConnections) {
            events.loginRejected(session.ipAddress, LoginRejection.TOO_MANY_CONNECTIONS)
            session.close()
            return
        }
        val login = PendingLogin(session, events, clock)
        if (login.step() != LoginProgress.InProgress) {
            login.close()
            return
        }
        pending += login
        wakeAt(login.deadline)
    }

    // A session libssh failed while polling gives no callback, so each client is asked, here and not in the poll,
    // so that it happens after the loop has read the time it forgets the wakes by.
    private fun signalEndedClients() {
        handedOver.forEach(LibSshConnection::notifyIfDisconnected)
    }

    private fun handOver(login: PendingLogin, ready: LoginProgress.Completed): ClientConnection {
        lateinit var client: LibSshConnection
        client = LibSshConnection(login.session, ready, clock, wakeAt, onClose = { handedOver.remove(client) })
        client.startReading()
        handedOver += client
        return client
    }
}
