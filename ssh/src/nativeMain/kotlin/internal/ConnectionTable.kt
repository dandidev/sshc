package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.log.quoted
import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.WAIT_WITHOUT_LIMIT
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

// How much later than a login's limit or a graceful close's grace the wait ends: so that the time has surely passed
// when the loop looks, and times this close to one another are dealt with in one wake.
internal val WAKE_SLACK = 250.milliseconds

private const val NANOS_PER_MILLI = 1_000_000L

/**
 * The connections: the logins in progress, so that the program sees only logged-in clients, and the clients
 * handed over, which it keeps so that it can tell the program when one has ended or runs out of time. It counts
 * every connection until closed, for [maxConnections], and accepts one a round: more waiting keep the socket
 * readable. The times its logins and clients run out are theirs, so it reads them when asked how long to wait, and
 * a time goes with the login or client it belongs to. Reactor thread only.
 */
internal class ConnectionTable(
    private val acceptSessionOrNull: () -> SshSession?,
    private val maxConnections: Int,
    private val clock: () -> Duration,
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
                is LoginProgress.Failed, is LoginProgress.Rejected -> endUnfinished(login, status)
                is LoginProgress.Completed -> finished += handOver(login, status)
            }
            logins.remove()
        }
        hasMoreWork = pending.any { it.hasPendingWork }
        return finished
    }

    /**
     * Returns [timeoutMs] shortened so that the wait ends [WAKE_SLACK] after the earliest time a login or a client
     * runs out, 0 if a login has more to do at once; [WAIT_WITHOUT_LIMIT] stays without a limit if nothing runs out.
     */
    fun shortenedTimeoutMs(timeoutMs: Int): Int {
        if (hasMoreWork) return 0
        val deadline = (pending.map { it.deadline } + handedOver.mapNotNull { it.graceDeadline }).minOrNull()
            ?: return timeoutMs
        val nanos = (deadline + WAKE_SLACK - clock()).inWholeNanoseconds
        val untilDeadline = ((nanos + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        return if (timeoutMs == WAIT_WITHOUT_LIMIT) untilDeadline else minOf(timeoutMs, untilDeadline)
    }

    /** Closes the logins in progress; handed-over clients are the program's to close. */
    fun close() {
        pending.forEach(PendingLogin::close)
        pending.clear()
    }

    private fun admitNewClient() {
        val session = acceptSessionOrNull() ?: return
        if (pending.size + handedOver.size >= maxConnections) {
            logRejected(session.clientAddress, fingerprint = null, LoginRejection.TOO_MANY_CONNECTIONS)
            session.close()
            return
        }
        val login = PendingLogin(session, clock)
        val status = login.step()
        if (status != LoginProgress.InProgress) {
            endUnfinished(login, status)
            return
        }
        pending += login
    }

    // A login that ends without handing over a client is logged once, and closed. A first step can't complete a
    // login, as the client needs answers first; such a login would be closed unreported, as before.
    private fun endUnfinished(login: PendingLogin, status: LoginProgress) {
        when (status) {
            is LoginProgress.Failed -> logFailed(login, status)
            is LoginProgress.Rejected -> logRejected(login.clientAddress, login.fingerprint, status.reason)
            LoginProgress.InProgress, is LoginProgress.Completed -> {}
        }
        login.close()
    }

    private fun logFailed(login: PendingLogin, failed: LoginProgress.Failed) {
        val error = failed.error?.let { " (${quoted(it)})" }.orEmpty() // libssh can repeat what the client sent
        val message = "failed: ${failed.end.words}$error"
        Log.info(SshLogEvent.LOGIN, message, address = login.clientAddress, fingerprint = login.fingerprint)
    }

    private fun logRejected(clientAddress: String, fingerprint: String?, reason: LoginRejection) {
        Log.info(SshLogEvent.LOGIN, "dropped: ${reason.words}", address = clientAddress, fingerprint = fingerprint)
    }

    // A session libssh failed while polling gives no callback, so each client is asked, here and not in the poll,
    // so that it happens after the loop has read the time it forgets the wakes by.
    private fun signalEndedClients() {
        handedOver.forEach(LibSshConnection::notifyIfDisconnected)
    }

    private fun handOver(login: PendingLogin, ready: LoginProgress.Completed): ClientConnection {
        lateinit var client: LibSshConnection
        client = LibSshConnection(login.session, ready, clock, onClose = { handedOver.remove(client) })
        client.startReading()
        handedOver += client
        return client
    }
}
