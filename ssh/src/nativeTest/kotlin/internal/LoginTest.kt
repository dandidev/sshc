package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.internal.FakeSshSession.Answer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val FINGERPRINT = "SHA256:abcdefghijk"

/** One login, step by step, against a fake session: the login rules without libssh or sockets. */
class LoginTest {
    private var now = Duration.ZERO
    private val session = FakeSshSession()
    private val events = FakeServerEvents()
    private val login = Login(session, events, { now })

    private fun clientSends(vararg requests: SshRequest) {
        session.requests += requests
    }

    private fun signedBy(username: String) = SshRequest.PublicKeyAuth.Signed(username, FINGERPRINT)

    // Advances as a reactor would, round after round, while the login has more to do right away.
    private fun advanceAll(): LoginStatus {
        var status = login.advance()
        while (status == LoginStatus.Pending && login.hasMoreWork) status = login.advance()
        return status
    }

    @Test
    fun `a key exchange still in progress keeps the login pending`() {
        session.keyExchange = KeyExchangeStatus.Pending
        assertEquals(LoginStatus.Pending, login.advance())
        assertFalse(session.isOnlyPublicKeyAuthAllowed)
    }

    @Test
    fun `a failed key exchange fails the login and is reported`() {
        session.keyExchange = KeyExchangeStatus.Failed("no common algorithm")
        assertEquals(LoginStatus.Failed, login.advance())
        assertEquals(listOf("kex error: no common algorithm"), events.errors)
    }

    @Test
    fun `after the key exchange only public keys are offered`() {
        login.advance()
        assertTrue(session.isOnlyPublicKeyAuthAllowed)
    }

    @Test
    fun `a probe is answered by asking for a signature`() {
        clientSends(SshRequest.PublicKeyAuth.Probe)
        assertEquals(LoginStatus.Pending, login.advance())
        assertEquals(listOf(Answer.SIGNATURE_ASKED), session.answers)
    }

    @Test
    fun `a signed key authenticates the user and is reported as it was sent`() {
        clientSends(signedBy("* alice"))
        login.advance()
        assertEquals(listOf(Answer.AUTH_ACCEPTED), session.answers)
        assertEquals(listOf("* alice $FINGERPRINT"), events.authenticated)
    }

    @Test
    fun `an unverified key is refused`() {
        clientSends(SshRequest.PublicKeyAuth.Unverified)
        assertEquals(LoginStatus.Pending, login.advance())
        assertEquals(listOf(Answer.REFUSED), session.answers)
    }

    @Test
    fun `an unreadable key fails the login`() {
        clientSends(SshRequest.PublicKeyAuth.Unreadable)
        assertEquals(LoginStatus.Failed, login.advance())
    }

    @Test
    fun `too many public key requests drop the client`() {
        repeat(MAX_AUTH_REQUESTS) { clientSends(SshRequest.PublicKeyAuth.Probe) }
        assertEquals(LoginStatus.Pending, advanceAll(), "at the limit")
        clientSends(SshRequest.PublicKeyAuth.Probe)
        assertEquals(LoginStatus.Dropped(LoginDropReason.TOO_MANY_AUTH_REQUESTS), advanceAll())
    }

    @Test
    fun `other ways to authenticate are refused without counting towards the limit`() {
        repeat(MAX_AUTH_REQUESTS + 1) { clientSends(SshRequest.OtherAuth) }
        clientSends(signedBy("alice"))
        assertEquals(LoginStatus.Pending, advanceAll())
        assertEquals(List(MAX_AUTH_REQUESTS + 1) { Answer.REFUSED } + Answer.AUTH_ACCEPTED, session.answers)
    }

    @Test
    fun `requests out of turn are refused`() {
        clientSends(SshRequest.SessionChannel) // before the auth
        clientSends(signedBy("alice"), SshRequest.Shell) // before the channel
        clientSends(SshRequest.SessionChannel, SshRequest.Other) // a pty instead of the shell
        assertEquals(LoginStatus.Pending, login.advance())
        assertEquals(
            listOf(Answer.REFUSED, Answer.AUTH_ACCEPTED, Answer.REFUSED, Answer.CHANNEL_ACCEPTED, Answer.REFUSED),
            session.answers,
        )
    }

    @Test
    fun `the shell finishes the login with the channel and the username as sent`() {
        clientSends(signedBy("* alice"), SshRequest.SessionChannel, SshRequest.Shell)
        val status = login.advance()
        assertTrue(status is LoginStatus.Ready, "$status")
        assertSame<SshChannel?>(session.channel, status.channel)
        assertEquals("* alice", status.username)
        assertEquals(FINGERPRINT, status.fingerprint)
        assertEquals(Answer.SHELL_ACCEPTED, session.answers.last())
    }

    @Test
    fun `a finished login has the session discard further requests`() {
        clientSends(signedBy("alice"), SshRequest.SessionChannel)
        login.advance()
        assertFalse(session.isDiscardingRequests, "not before the shell")
        clientSends(SshRequest.Shell)
        login.advance()
        assertTrue(session.isDiscardingRequests)
    }

    @Test
    fun `a channel that can't be opened fails the login`() {
        session.channel = null
        clientSends(signedBy("alice"), SshRequest.SessionChannel)
        assertEquals(LoginStatus.Failed, login.advance())
    }

    @Test
    fun `a login that takes too long drops the client`() {
        now = LOGIN_TIMEOUT - 1.seconds
        assertEquals(LoginStatus.Pending, login.advance(), "before the timeout")
        now = LOGIN_TIMEOUT
        assertEquals(LoginStatus.Dropped(LoginDropReason.LOGIN_TIMEOUT), login.advance())
    }

    @Test
    fun `a burst of requests is served over several rounds`() {
        repeat(MAX_SSH_MESSAGES_PER_ROUND + 1) { clientSends(SshRequest.OtherAuth) }
        login.advance()
        assertTrue(login.hasMoreWork, "after the first round")
        assertEquals(1, session.requests.size)
        login.advance()
        assertFalse(login.hasMoreWork, "after the second round")
    }

    @Test
    fun `a dropped socket fails the login`() {
        session.isConnected = false
        assertEquals(LoginStatus.Failed, login.advance())
    }

    @Test
    fun `a dropped socket fails the login during the key exchange`() {
        session.keyExchange = KeyExchangeStatus.Pending
        session.isConnected = false
        assertEquals(LoginStatus.Failed, login.advance())
    }

    @Test
    fun `closing the login closes the session`() {
        login.close()
        assertTrue(session.isClosed)
    }
}
