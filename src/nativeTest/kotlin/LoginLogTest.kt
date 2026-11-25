package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginRejection
import io.github.dandidev.sshc.ssh.AuthResult
import io.github.dandidev.sshc.ssh.LoginEnd
import io.github.dandidev.sshc.ssh.LoginEvent
import io.github.dandidev.sshc.ssh.RefusedRequest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val ADDRESS = "203.0.113.7:50001"

/** The log lines the logins leave. */
class LoginLogTest {
    private val logLines = mutableListOf<String>()
    private val log = Log(output = { logLines += it })

    private fun loginLog() = LoginLog(log)

    private fun logged(): List<String> {
        log.close()
        runBlocking { log.drain() }
        return logLines
    }

    @Test
    fun `a dropped login is logged with its reason`() {
        loginLog().loginEvent(LoginEvent.Rejected(ADDRESS, LoginRejection.TOO_MANY_AUTH_REQUESTS))
        val line = logged().single()
        assertTrue(line.endsWith(";DROP;;$ADDRESS;;;;TOO_MANY_AUTH_REQUESTS;"), line)
    }

    @Test
    fun `an attempt to authenticate is logged`() {
        loginLog().loginEvent(LoginEvent.Auth(ADDRESS, "root", null, AuthResult.PASSWORD_REFUSED))
        val line = logged().single()
        assertTrue(line.endsWith(";AUTH;;$ADDRESS;;root;;PASSWORD_REFUSED;"), line)
    }

    @Test
    fun `a refused request is logged`() {
        loginLog().loginEvent(LoginEvent.RequestRefused(ADDRESS, "alice", "SHA256:abc", RefusedRequest.EXEC))
        val line = logged().single()
        assertTrue(line.endsWith(";REQUEST;;$ADDRESS;SHA256:abc;alice;;EXEC_REFUSED;"), line)
    }

    @Test
    fun `a failed login is logged with where it ended`() {
        loginLog().loginEvent(LoginEvent.Failed(ADDRESS, LoginEnd.CLOSED_DURING_LOGIN, null))
        val line = logged().single()
        assertTrue(line.endsWith(";LOGIN_FAILED;;$ADDRESS;;;;CLOSED_DURING_LOGIN;"), line)
    }

    @Test
    fun `an error goes to the log as it is`() {
        loginLog().error("kex error: no common algorithm")
        assertTrue(logged().single().endsWith(";NOTE;;;;;;;kex error: no common algorithm"))
    }
}
