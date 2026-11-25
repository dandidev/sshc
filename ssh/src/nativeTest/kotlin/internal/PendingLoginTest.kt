package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginRejection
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
class PendingLoginTest {
    private var now = Duration.ZERO
    private val session = FakeSshSession()
    private val events = FakeLoginListener()
    private val login = PendingLogin(session, events, { now })

    private fun clientSends(vararg requests: SshRequest) {
        session.requests += requests
    }

    private fun signedBy(username: String) = SshRequest.PublicKeyAuth.SignedKey(username, FINGERPRINT)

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
    fun `a failed key exchange fails the login and is reported`() {
        session.keyExchange = KeyExchangeStatus.Failed("no common algorithm")
        assertEquals(LoginProgress.Failed, login.step())
        assertEquals(listOf("kex error: no common algorithm"), events.errors)
    }

    @Test
    fun `after the key exchange only public keys are offered`() {
        login.step()
        assertTrue(session.isOnlyPublicKeyAuthAllowed)
    }

    @Test
    fun `a probe is answered by asking for a signature`() {
        clientSends(SshRequest.PublicKeyAuth.KeyQuery)
        assertEquals(LoginProgress.InProgress, login.step())
        assertEquals(listOf(Answer.SIGNATURE_ASKED), session.answers)
    }

    @Test
    fun `a signed key authenticates the user`() {
        clientSends(signedBy("* alice"))
        login.step()
        assertEquals(listOf(Answer.AUTH_ACCEPTED), session.answers)
    }

    @Test
    fun `an unverified key is refused`() {
        clientSends(SshRequest.PublicKeyAuth.Unverified)
        assertEquals(LoginProgress.InProgress, login.step())
        assertEquals(listOf(Answer.REFUSED), session.answers)
    }

    @Test
    fun `an unreadable key fails the login`() {
        clientSends(SshRequest.PublicKeyAuth.Unreadable)
        assertEquals(LoginProgress.Failed, login.step())
    }

    @Test
    fun `too many public key requests drop the client`() {
        repeat(MAX_AUTH_REQUESTS) { clientSends(SshRequest.PublicKeyAuth.KeyQuery) }
        assertEquals(LoginProgress.InProgress, advanceAll(), "at the limit")
        clientSends(SshRequest.PublicKeyAuth.KeyQuery)
        assertEquals(LoginProgress.Rejected(LoginRejection.TOO_MANY_AUTH_REQUESTS), advanceAll())
    }

    @Test
    fun `other ways to authenticate are refused without counting towards the limit`() {
        repeat(MAX_AUTH_REQUESTS + 1) { clientSends(SshRequest.OtherAuthMethod) }
        clientSends(signedBy("alice"))
        assertEquals(LoginProgress.InProgress, advanceAll())
        assertEquals(List(MAX_AUTH_REQUESTS + 1) { Answer.REFUSED } + Answer.AUTH_ACCEPTED, session.answers)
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
        assertEquals("* alice", status.username)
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
    fun `a channel that can't be opened fails the login`() {
        session.channel = null
        clientSends(signedBy("alice"), SshRequest.SessionChannel)
        assertEquals(LoginProgress.Failed, login.step())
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
        repeat(MAX_REQUESTS_PER_STEP + 1) { clientSends(SshRequest.OtherAuthMethod) }
        login.step()
        assertTrue(login.hasPendingWork, "after the first round")
        assertEquals(1, session.requests.size)
        login.step()
        assertFalse(login.hasPendingWork, "after the second round")
    }

    @Test
    fun `a dropped socket fails the login`() {
        session.isConnected = false
        assertEquals(LoginProgress.Failed, login.step())
    }

    @Test
    fun `a dropped socket fails the login during the key exchange`() {
        session.keyExchange = KeyExchangeStatus.Pending
        session.isConnected = false
        assertEquals(LoginProgress.Failed, login.step())
    }

    @Test
    fun `closing the login closes the session`() {
        login.close()
        assertTrue(session.isClosed)
    }
}
