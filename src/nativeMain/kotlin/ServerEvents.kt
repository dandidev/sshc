package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginRejection
import io.github.dandidev.sshc.ssh.LoginListener

/** The program's listener for what the ssh module tells of the logins, giving it to the [log]. Reactor thread only. */
internal class ServerEvents(private val log: Log) : LoginListener {
    override fun loginRejected(ipAddress: String, reason: LoginRejection) {
        log.write(LogEntry.LoginDropped(ipAddress, reason.toDropReason()))
    }

    override fun error(text: String) {
        log.write(LogEntry.Note(text))
    }
}
