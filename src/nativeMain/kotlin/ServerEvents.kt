package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.SshServerEvents

/** The program's listener for what the ssh module tells of the logins, giving it to the [log]. Reactor thread only. */
internal class ServerEvents(private val log: Log) : SshServerEvents {
    override fun onLoginDropped(clientIp: String, reason: LoginDropReason) {
        log.write(LogEntry.LoginDropped(clientIp, reason.toDropReason()))
    }

    override fun onError(text: String) {
        log.write(LogEntry.Note(text))
    }
}
