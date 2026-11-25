package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginRejection
import io.github.dandidev.sshc.ssh.AuthResult
import io.github.dandidev.sshc.ssh.LoginEnd
import io.github.dandidev.sshc.ssh.LoginEvent
import io.github.dandidev.sshc.ssh.RefusedRequest
import io.github.dandidev.sshc.ssh.internal.FakeSshSession.Answer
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
    private val events = FakeLoginListener()
    private val login = PendingLogin(session, events, { now })

    private fun clientSends(vararg requests: SshRequest) {
        session.requests += requests
    }

    private fun signedBy(name: String) = SshRequest.PublicKeyAuth.SignedKey(username(name), FINGERPRINT)

    private fun auth(name: String, result: AuthResult, fingerprint: String? = null): LoginEvent =
        LoginEvent.Auth(session.clientAddress, username(name), fingerprint, result)

    private fun refused(name: String, request: RefusedRequest): LoginEvent =
        LoginEvent.RequestRefused(session.clientAddress, username(name), FINGERPRINT, request)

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
    fun `a probe is answered by asking for a signature and reported`() {
        clientSends(SshRequest.PublicKeyAuth.KeyQuery(username("alice")))
        assertEquals(LoginProgress.InProgress, login.step())
        assertEquals(listOf(Answer.SIGNATURE_ASKED), session.answers)
        assertEquals(listOf(auth("alice", AuthResult.KEY_OFFERED)), events.events)
    }

    @Test
    fun `a signed key authenticates the user and is reported with its fingerprint`() {
        clientSends(signedBy("* alice"))
        login.step()
        assertEquals(listOf(Answer.AUTH_ACCEPTED), session.answers)
        assertEquals(listOf(auth("* alice", AuthResult.KEY_ACCEPTED, FINGERPRINT)), events.events)
    }

    @Test
    fun `an unverified key is refused and reported`() {
        clientSends(SshRequest.PublicKeyAuth.Unverified(username("alice")))
        assertEquals(LoginProgress.InProgress, login.step())
        assertEquals(listOf(Answer.REFUSED), session.answers)
        assertEquals(listOf(auth("alice", AuthResult.KEY_REFUSED)), events.events)
    }

    @Test
    fun `a password is refused and reported with the user name`() {
        clientSends(SshRequest.PasswordAuth(username("root")), SshRequest.PasswordAuth(username("admin")))
        assertEquals(LoginProgress.InProgress, login.step())
        assertEquals(listOf(Answer.REFUSED, Answer.REFUSED), session.answers)
        assertEquals(listOf(auth("root", AuthResult.PASSWORD_REFUSED), auth("admin", AuthResult.PASSWORD_REFUSED)), events.events)
    }

    @Test
    fun `another way to authenticate is refused and reported`() {
        clientSends(SshRequest.OtherAuthMethod(username("alice")))
        login.step()
        assertEquals(listOf(Answer.REFUSED), session.answers)
        assertEquals(listOf(auth("alice", AuthResult.METHOD_REFUSED)), events.events)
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
        assertEquals(MAX_AUTH_REQUESTS, events.events.size, "the request over the limit is not reported as an attempt")
    }

    @Test
    fun `a request that is not to authenticate does not count towards the limit and is not reported`() {
        repeat(MAX_AUTH_REQUESTS + 1) { clientSends(SshRequest.Other) }
        clientSends(signedBy("alice"))
        assertEquals(LoginProgress.InProgress, advanceAll())
        assertEquals(List(MAX_AUTH_REQUESTS + 1) { Answer.REFUSED } + Answer.AUTH_ACCEPTED, session.answers)
        assertEquals(listOf(auth("alice", AuthResult.KEY_ACCEPTED, FINGERPRINT)), events.events)
    }

    @Test
    fun `an exec is refused and reported and the shell still finishes the login`() {
        clientSends(signedBy("alice"), SshRequest.SessionChannel, SshRequest.ExecRequest, SshRequest.ShellRequest)
        assertIs<LoginProgress.Completed>(advanceAll())
        assertEquals(Answer.REFUSED, session.answers[2])
        assertEquals(refused("alice", RefusedRequest.EXEC), events.events.last())
    }

    @Test
    fun `another request after the authentication is refused and reported`() {
        clientSends(signedBy("alice"), SshRequest.Other, SshRequest.SessionChannel, SshRequest.Other)
        login.step()
        assertEquals(listOf(refused("alice", RefusedRequest.OTHER), refused("alice", RefusedRequest.OTHER)), events.events.drop(1))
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
    fun `closing the login closes the session`() {
        login.close()
        assertTrue(session.isClosed)
    }
}
