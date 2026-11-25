package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginEvent
import io.github.dandidev.sshc.ssh.LoginListener

/** The program's listener for what the ssh module tells of the logins, giving each event to the [log]. Reactor thread only. */
internal class LoginLog(private val log: Log) : LoginListener {
    override fun loginEvent(event: LoginEvent) {
        log.queue(
            when (event) {
                is LoginEvent.Auth -> LogEntry.Auth(event.clientAddress, event.sshUsername, event.keyFingerprint, event.result)
                is LoginEvent.RequestRefused ->
                    LogEntry.RequestRefused(event.clientAddress, event.sshUsername, event.keyFingerprint, event.request)
                is LoginEvent.Failed -> LogEntry.LoginFailed(event.clientAddress, event.end, event.error)
                is LoginEvent.Rejected -> LogEntry.LoginDropped(event.clientAddress, event.reason.toDropReason())
            },
        )
    }

    override fun error(text: String) {
        log.queue(LogEntry.Note(text))
    }
}
