package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.log.quoted
import kotlin.time.Duration

/**
 * The logins in progress, so that nobody else sees a client before it has logged in: it starts each one, steps it,
 * hands a finished one on, and logs and closes one that ends otherwise. A login's time limit is read from [clock].
 * Reactor thread only.
 */
internal class LoginHandler(private val clock: () -> Duration) {
    private val pending = mutableListOf<PendingLogin>()

    /** The number of logins in progress. */
    val count: Int get() = pending.size

    /** Whether a login has more to do without waiting for its socket. */
    var hasMoreWork = false
        private set

    /** The times the logins in progress run out. */
    val deadlines: List<Duration> get() = pending.map { it.deadline }

    /** Takes the first step of the login of [session] and keeps it, unless it ends there. */
    fun start(session: SshSession) {
        val login = PendingLogin(session, clock)
        val status = login.step()
        if (status != LoginProgress.InProgress) {
            endUnfinished(login, status)
            return
        }
        pending += login
    }

    /** Logs and closes [session] without a login, as the server has no room for it. */
    fun reject(session: SshSession) {
        logRejected(session.clientAddress, fingerprint = null, LoginRejection.TOO_MANY_CONNECTIONS)
        session.close()
    }

    /** Steps every login, and gives each one that finishes to [onCompleted], which owns its session from then on. */
    fun step(onCompleted: (PendingLogin, LoginProgress.Completed) -> Unit) {
        val logins = pending.iterator()
        while (logins.hasNext()) {
            val login = logins.next()
            when (val status = login.step()) {
                LoginProgress.InProgress -> continue
                is LoginProgress.Failed, is LoginProgress.Rejected -> endUnfinished(login, status)
                is LoginProgress.Completed -> onCompleted(login, status)
            }
            logins.remove()
        }
        hasMoreWork = pending.any { it.hasPendingWork }
    }

    /** Closes the logins in progress. */
    fun close() {
        pending.forEach(PendingLogin::close)
        pending.clear()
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
}
