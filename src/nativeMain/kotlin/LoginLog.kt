package io.github.dandidev.sshc

import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.log.quoted
import io.github.dandidev.sshc.ssh.AuthResult
import io.github.dandidev.sshc.ssh.LoginEnd
import io.github.dandidev.sshc.ssh.LoginEvent
import io.github.dandidev.sshc.ssh.LoginListener
import io.github.dandidev.sshc.ssh.RefusedRequest

/** The program's listener for what the ssh module tells of the logins, logging each event. Reactor thread only. */
internal class LoginLog : LoginListener {
    override fun loginEvent(event: LoginEvent) {
        Log.info(textOf(event))
    }

    override fun error(text: String) {
        Log.error(text)
    }

    private fun textOf(event: LoginEvent): String = when (event) {
        is LoginEvent.Auth -> {
            val key = event.keyFingerprint?.let { " $it" }.orEmpty()
            "Auth ${quoted(event.sshUsername.toBytes())} from ${event.clientAddress}: ${wordsOf(event.result)}$key"
        }
        is LoginEvent.RequestRefused ->
            "Refused ${wordsOf(event.request)} of ${quoted(event.sshUsername.toBytes())} ${event.keyFingerprint} from ${event.clientAddress}"
        is LoginEvent.Failed -> {
            val error = event.error?.let { " (${quoted(it)})" }.orEmpty() // libssh can repeat what the client sent
            "Login from ${event.clientAddress} failed: ${wordsOf(event.end)}$error"
        }
        is LoginEvent.Rejected -> "Dropped ${event.clientAddress} during login: ${event.reason.toDropReason().words}"
    }

    private fun wordsOf(result: AuthResult): String = when (result) {
        AuthResult.PASSWORD_REFUSED -> "password refused"
        AuthResult.METHOD_REFUSED -> "method refused"
        AuthResult.KEY_OFFERED -> "key offered"
        AuthResult.KEY_REFUSED -> "key refused"
        AuthResult.KEY_ACCEPTED -> "key accepted"
    }

    private fun wordsOf(request: RefusedRequest): String = when (request) {
        RefusedRequest.EXEC -> "exec"
        RefusedRequest.OTHER -> "request"
    }

    private fun wordsOf(end: LoginEnd): String = when (end) {
        LoginEnd.CLOSED_BEFORE_SSH -> "closed before SSH"
        LoginEnd.KEX_FAILED -> "key exchange failed"
        LoginEnd.CLOSED_DURING_LOGIN -> "closed during login"
        LoginEnd.LOGIN_ERROR -> "login error"
    }
}
