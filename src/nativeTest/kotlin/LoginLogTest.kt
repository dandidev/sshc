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
        assertTrue(line.endsWith("\tDROP\t\t$ADDRESS\t\t\t\tTOO_MANY_AUTH_REQUESTS\t"), line)
    }

    @Test
    fun `an attempt to authenticate is logged`() {
        loginLog().loginEvent(LoginEvent.Auth(ADDRESS, username("root"), null, AuthResult.PASSWORD_REFUSED))
        val line = logged().single()
        assertTrue(line.endsWith("\tAUTH\t\t$ADDRESS\t\troot\t\tPASSWORD_REFUSED\t"), line)
    }

    @Test
    fun `a refused request is logged`() {
        loginLog().loginEvent(LoginEvent.RequestRefused(ADDRESS, username("alice"), "SHA256:abc", RefusedRequest.EXEC))
        val line = logged().single()
        assertTrue(line.endsWith("\tREQUEST\t\t$ADDRESS\tSHA256:abc\talice\t\tEXEC_REFUSED\t"), line)
    }

    @Test
    fun `a failed login is logged with where it ended`() {
        loginLog().loginEvent(LoginEvent.Failed(ADDRESS, LoginEnd.CLOSED_DURING_LOGIN, null))
        val line = logged().single()
        assertTrue(line.endsWith("\tLOGIN_FAILED\t\t$ADDRESS\t\t\t\tCLOSED_DURING_LOGIN\t"), line)
    }

    @Test
    fun `an error goes to the log as it is`() {
        loginLog().error("kex error: no common algorithm")
        assertTrue(logged().single().endsWith("\tNOTE\t\t\t\t\t\t\tkex error: no common algorithm"))
    }
}
