package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.AuthResult
import io.github.dandidev.sshc.ssh.LoginEnd
import io.github.dandidev.sshc.ssh.LoginEvent
import io.github.dandidev.sshc.ssh.LoginRejection
import io.github.dandidev.sshc.ssh.RefusedRequest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

private const val ADDRESS = "203.0.113.7:50001"
private const val KEY = "SHA256:abc"

/** The log lines the logins leave. */
class LoginLogTest {
    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    private fun line(event: LoginEvent): String {
        LoginLog().loginEvent(event)
        return takeLogged().single()
    }

    @Test
    fun `a dropped login is logged with its reason`() = assertEquals(
        "INFO Dropped $ADDRESS during login: too many auth requests",
        line(LoginEvent.Rejected(ADDRESS, LoginRejection.TOO_MANY_AUTH_REQUESTS)),
    )

    @Test
    fun `an attempt to authenticate is logged with the user name`() = assertEquals(
        "INFO Auth 'root' from $ADDRESS: password refused",
        line(LoginEvent.Auth(ADDRESS, username("root"), null, AuthResult.PASSWORD_REFUSED)),
    )

    @Test
    fun `an accepted key is logged with its fingerprint`() = assertEquals(
        "INFO Auth 'alice' from $ADDRESS: key accepted $KEY",
        line(LoginEvent.Auth(ADDRESS, username("alice"), KEY, AuthResult.KEY_ACCEPTED)),
    )

    @Test
    fun `a user name cannot end its quotes or start another line`() = assertEquals(
        "INFO Auth 'x\\x27 from\\x0a' from $ADDRESS: key offered",
        line(LoginEvent.Auth(ADDRESS, username("x' from\n"), null, AuthResult.KEY_OFFERED)),
    )

    @Test
    fun `a refused exec and another refused request are logged as such`() {
        assertEquals(
            "INFO Refused exec of 'alice' $KEY from $ADDRESS",
            line(LoginEvent.RequestRefused(ADDRESS, username("alice"), KEY, RefusedRequest.EXEC)),
        )
        assertEquals(
            "INFO Refused request of 'alice' $KEY from $ADDRESS",
            line(LoginEvent.RequestRefused(ADDRESS, username("alice"), KEY, RefusedRequest.OTHER)),
        )
    }

    @Test
    fun `a failed login is logged with where it ended and libssh's explanation`() = assertEquals(
        "INFO Login from $ADDRESS failed: key exchange failed ('no common algorithm')",
        line(LoginEvent.Failed(ADDRESS, LoginEnd.KEX_FAILED, "no common algorithm")),
    )

    @Test
    fun `an explanation that repeats the client cannot end its quotes`() = assertEquals(
        "INFO Login from $ADDRESS failed: key exchange failed ('client [x\\x27)\\x0a]')",
        line(LoginEvent.Failed(ADDRESS, LoginEnd.KEX_FAILED, "client [x')\n]")),
    )

    @Test
    fun `a failed login without an explanation is logged with where it ended`() = assertEquals(
        "INFO Login from $ADDRESS failed: closed during login",
        line(LoginEvent.Failed(ADDRESS, LoginEnd.CLOSED_DURING_LOGIN, null)),
    )

    @Test
    fun `an error of the server goes to the log as an error`() {
        LoginLog().error("accept error: x")
        assertEquals(listOf("ERROR accept error: x"), takeLogged())
    }
}
