package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.NickPolicy
import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.SshServerEvents
import kotlin.time.Clock.System.now as wallClockNow

/** The program's listener for login events, writing them as log lines in its format. Reactor thread only. */
internal class ServerEvents(private val logQueue: LogQueue) : SshServerEvents {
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
