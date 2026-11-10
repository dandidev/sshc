package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.NickPolicy
import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.SshServerEvents
import kotlin.time.Clock.System.now as wallClockNow
import kotlin.time.Duration

/**
 * The program's side of the SSH server: who may connect, and what the logins leave in the log.
 *
 * It exists because these belong to the program, not to SSH: the connection limits come from its command
 * line and its [admission] rules, and the log lines follow its format. It decides at time [clock] and
 * writes to [logQueue]. Reactor thread only, like the server that calls it.
 */
internal class ServerEvents(
    private val admission: Admission,
    private val logQueue: LogQueue,
    private val clock: () -> Duration,
) : SshServerEvents {
    override fun mayConnect(clientIp: String, connectionsFromIp: Int, totalConnections: Int): Boolean {
        if (admission.tryAdmit(clientIp, totalConnections, connectionsFromIp, clock())) return true
        logQueue.enqueueDrop(clientIp, DropReason.TOO_MANY_CONNECTIONS)
        return false
    }

    override fun onAuthenticated(username: String, fingerprint: String) {
        logQueue.enqueue("${wallClockNow()};Connect;${toLogField(NickPolicy.cleanNick(username, fingerprint))};$fingerprint")
    }

    override fun onLoginDropped(clientIp: String, reason: LoginDropReason) {
        logQueue.enqueueDrop(clientIp, reason.toDropReason())
    }

    override fun onError(text: String) {
        logQueue.enqueue(text)
    }
}
