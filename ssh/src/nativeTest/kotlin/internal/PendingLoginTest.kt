package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.internal.FakeSshSession.Answer
import io.github.dandidev.sshc.ssh.takeLogged
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val FINGERPRINT = "SHA256:abcdefghijk"

/** One login, step by step, against a fake session: the login rules without libssh or sockets. */
class PendingLoginTest {
    private var now = Duration.ZERO
    private val session = FakeSshSession()
    private val login = PendingLogin(session, { now })
    private val logLines = mutableListOf<String>()

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    // Every line logged since the test began.
    private fun logged(): List<String> = logLines.also { it += takeLogged() }

    private fun clientSends(vararg requests: SshRequest) {
        session.requests += requests
    }

    private fun signedBy(name: String) = SshRequest.PublicKeyAuth.SignedKey(username(name), FINGERPRINT)

    private fun auth(name: String, result: String, fingerprint: String = "-") =
        "INFO ${session.clientAddress} $fingerprint - auth $result, username '$name'"

    private fun refused(name: String, what: String) =
        "INFO ${session.clientAddress} $FINGERPRINT - request $what, username '$name'"

    // Advances as a reactor would, round after round, while the login has more to do right away.
    private fun advanceAll(): LoginProgress {
        var status = login.step()
        while (status == LoginProgress.InProgress && login.hasPendingWork) status = login.step()
        return status
    }

    @Test
    fun `a key exchange still in progress keeps the login pending`() {
        session.keyExchange = KeyExchangeStatus.Pending
        assertEquals(LoginProgress.InProgress, login.step())
        assertFalse(session.isOnlyPublicKeyAuthAllowed)
    }

    @Test
    fun `a failed key exchange fails the login with libssh's explanation`() {
        session.keyExchange = KeyExchangeStatus.Failed("no common algorithm")
        assertEquals(LoginProgress.Failed(LoginEnd.KEX_FAILED, "no common algorithm"), login.step())
    }

    @Test
    fun `after the key exchange only public keys are offered`() {
        login.step()
        assertTrue(session.isOnlyPublicKeyAuthAllowed)
    }

    @Test
    fun `a probe is answered by asking for a signature and logged`() {
        clientSends(SshRequest.PublicKeyAuth.KeyQuery(username("alice")))
        assertEquals(LoginProgress.InProgress, login.step())
        assertEquals(listOf(Answer.SIGNATURE_ASKED), session.answers)
        assertEquals(listOf(auth("alice", "key offered")), logged())
    }

    @Test
    fun `a signed key authenticates the user and is logged with its fingerprint`() {
        clientSends(signedBy("* alice"))
        login.step()
        assertEquals(listOf(Answer.AUTH_ACCEPTED), session.answers)
        assertEquals(listOf(auth("* alice", "key accepted", FINGERPRINT)), logged())
    }

    @Test
    fun `an unverified key is refused and logged`() {
        clientSends(SshRequest.PublicKeyAuth.Unverified(username("alice")))
        assertEquals(LoginProgress.InProgress, login.step())
        assertEquals(listOf(Answer.REFUSED), session.answers)
        assertEquals(listOf(auth("alice", "key refused")), logged())
    }

    @Test
    fun `a password is refused and logged with the user name`() {
        clientSends(SshRequest.PasswordAuth(username("root")), SshRequest.PasswordAuth(username("admin")))
        assertEquals(LoginProgress.InProgress, login.step())
        assertEquals(listOf(Answer.REFUSED, Answer.REFUSED), session.answers)
        assertEquals(listOf(auth("root", "password refused"), auth("admin", "password refused")), logged())
    }

    @Test
    fun `another way to authenticate is refused and logged`() {
        clientSends(SshRequest.OtherAuthMethod(username("alice")))
        login.step()
        assertEquals(listOf(Answer.REFUSED), session.answers)
        assertEquals(listOf(auth("alice", "method refused")), logged())
    }

    @Test
    fun `an unreadable key fails the login as an error of the login`() {
        clientSends(SshRequest.PublicKeyAuth.Unreadable)
        assertEquals(LoginEnd.LOGIN_ERROR, assertIs<LoginProgress.Failed>(login.step()).end)
    }

    @Test
    fun `too many requests to authenticate of any kind drop the client`() {
        repeat(MAX_AUTH_REQUESTS / 2) { clientSends(SshRequest.PasswordAuth(username("root")), SshRequest.OtherAuthMethod(username("root"))) }
        assertEquals(LoginProgress.InProgress, advanceAll(), "at the limit")
        clientSends(SshRequest.PasswordAuth(username("root")))
        assertEquals(LoginProgress.Rejected(LoginRejection.TOO_MANY_AUTH_REQUESTS), advanceAll())
        assertEquals(MAX_AUTH_REQUESTS, logged().size, "the request over the limit is not logged as an attempt")
    }

    @Test
    fun `a request that is not to authenticate does not count towards the limit and is not logged`() {
        repeat(MAX_AUTH_REQUESTS + 1) { clientSends(SshRequest.Other) }
        clientSends(signedBy("alice"))
        assertEquals(LoginProgress.InProgress, advanceAll())
        assertEquals(List(MAX_AUTH_REQUESTS + 1) { Answer.REFUSED } + Answer.AUTH_ACCEPTED, session.answers)
        assertEquals(listOf(auth("alice", "key accepted", FINGERPRINT)), logged())
    }

    @Test
    fun `an exec is refused and logged and the shell still finishes the login`() {
        clientSends(signedBy("alice"), SshRequest.SessionChannel, SshRequest.ExecRequest, SshRequest.ShellRequest)
        assertIs<LoginProgress.Completed>(advanceAll())
        assertEquals(Answer.REFUSED, session.answers[2])
        assertEquals(refused("alice", "exec refused"), logged().last())
    }

    @Test
    fun `another request after the authentication is refused and logged`() {
        clientSends(signedBy("alice"), SshRequest.Other, SshRequest.SessionChannel, SshRequest.Other)
        login.step()
        assertEquals(listOf(refused("alice", "refused"), refused("alice", "refused")), logged().drop(1))
    }

    @Test
    fun `requests out of turn are refused`() {
        clientSends(SshRequest.SessionChannel) // before the auth
        clientSends(signedBy("alice"), SshRequest.ShellRequest) // before the channel
        clientSends(SshRequest.SessionChannel, SshRequest.Other) // a pty instead of the shell
        assertEquals(LoginProgress.InProgress, login.step())
        assertEquals(
            listOf(Answer.REFUSED, Answer.AUTH_ACCEPTED, Answer.REFUSED, Answer.CHANNEL_ACCEPTED, Answer.REFUSED),
            session.answers,
        )
    }

    @Test
    fun `the shell finishes the login with the channel and the username as sent`() {
        clientSends(signedBy("* alice"), SshRequest.SessionChannel, SshRequest.ShellRequest)
        val status = login.step()
        assertTrue(status is LoginProgress.Completed, "$status")
        assertSame<SshChannel?>(session.channel, status.channel)
        assertEquals(username("* alice"), status.username)
        assertEquals(FINGERPRINT, status.fingerprint)
        assertEquals(Answer.SHELL_ACCEPTED, session.answers.last())
    }

    @Test
    fun `a finished login has the session discard further requests`() {
        clientSends(signedBy("alice"), SshRequest.SessionChannel)
        login.step()
        assertFalse(session.isDiscardingRequests, "not before the shell")
        clientSends(SshRequest.ShellRequest)
        login.step()
        assertTrue(session.isDiscardingRequests)
    }

    @Test
    fun `a channel that can't be opened fails the login as an error of the login`() {
        session.channel = null
        clientSends(signedBy("alice"), SshRequest.SessionChannel)
        assertEquals(LoginEnd.LOGIN_ERROR, assertIs<LoginProgress.Failed>(login.step()).end)
    }

    @Test
    fun `a login that takes too long drops the client`() {
        now = LOGIN_TIMEOUT - 1.seconds
        assertEquals(LoginProgress.InProgress, login.step(), "before the timeout")
        now = LOGIN_TIMEOUT
        assertEquals(LoginProgress.Rejected(LoginRejection.LOGIN_TIMEOUT), login.step())
    }

    @Test
    fun `a burst of requests is served over several rounds`() {
        repeat(MAX_REQUESTS_PER_STEP + 1) { clientSends(SshRequest.Other) }
        login.step()
        assertTrue(login.hasPendingWork, "after the first round")
        assertEquals(1, session.requests.size)
        login.step()
        assertFalse(login.hasPendingWork, "after the second round")
    }

    @Test
    fun `a dropped socket after the key exchange ends the login during the login with libssh's explanation`() {
        session.isConnected = false
        session.lastError = "Socket error: disconnected"
        assertEquals(LoginProgress.Failed(LoginEnd.CLOSED_DURING_LOGIN, "Socket error: disconnected"), login.step())
    }

    @Test
    fun `a dropped socket during the key exchange ends the login before SSH`() {
        session.keyExchange = KeyExchangeStatus.Pending
        session.isConnected = false
        assertEquals(LoginProgress.Failed(LoginEnd.CLOSED_BEFORE_SSH, null), login.step())
    }

    @Test
    fun `a user name cannot end its quotes or start another line`() {
        clientSends(SshRequest.PasswordAuth(username("x' from\n")))
        login.step()
        assertEquals(listOf(auth("x\\x27 from\\x0a", "password refused")), logged())
    }

    @Test
    fun `closing the login closes the session`() {
        login.close()
        assertTrue(session.isClosed)
    }
}
