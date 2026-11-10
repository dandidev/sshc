package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.ssh.SshServerEvents
import kotlin.time.Duration

/**
 * The logins in progress: it starts one for each client the program lets in, advances them all, and hands
 * over the ones that are done.
 *
 * It exists so that the program sees no login at all, only clients that have logged in. It also counts the
 * connections the server holds, logins and handed-over clients alike until they're closed, since the
 * program's limits need them. It accepts at most one client a round: more waiting ones keep the socket
 * readable, so the next wait returns at once. Reactor thread only.
 */
internal class Logins(
    private val acceptOrNull: () -> SshSession?,
    private val events: SshServerEvents,
    private val clock: () -> Duration,
) {
    private val pending = mutableListOf<Login>()
    private val handedOver = mutableListOf<LoggedInClient>()

    /** True if the last [advance] left a login with more to do right away, without waiting for its socket. */
    var hasMoreWork = false
        private set

    /** Lets in a waiting client if the program allows, advances every login, and returns the finished ones. */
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

    /** Closes every login in progress. Handed-over clients are the program's to close. */
    fun close() {
        pending.forEach(Login::close)
        pending.clear()
    }

    private fun admitNewClient() {
        val session = acceptOrNull() ?: return
        val ip = session.clientIp
        val fromIp = pending.count { it.clientIp == ip } + handedOver.count { it.clientIp == ip }
        if (!events.mayConnect(ip, connectionsFromIp = fromIp, totalConnections = pending.size + handedOver.size)) {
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
