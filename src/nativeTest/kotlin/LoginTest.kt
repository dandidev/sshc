package io.github.dandidev.sshc

import io.github.dandidev.sshc.FakeClientSession.Answer
import io.github.dandidev.sshc.ssh.ClientChannel
import io.github.dandidev.sshc.ssh.ClientRequest
import io.github.dandidev.sshc.ssh.KeyExchangeStatus
import kotlinx.coroutines.runBlocking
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
    private val session = FakeClientSession()
    private val logLines = mutableListOf<String>()
    private val logQueue = LogQueue(output = { logLines += it })
    private val login = Login(session, logQueue, { now })

    private fun clientSends(vararg requests: ClientRequest) {
        session.requests += requests
    }

    private fun signedBy(username: String) = ClientRequest.PublicKeyAuth.Signed(username, FINGERPRINT)

    // Advances as a reactor would, round after round, while the login has more to do right away.
    private fun advanceAll(): LoginStatus {
        var status = login.advance()
        while (status == LoginStatus.Pending && login.hasMoreWork) status = login.advance()
        return status
    }

    private fun logged(): List<String> {
        logQueue.close()
        runBlocking { logQueue.drain() }
        return logLines
    }

    @Test
    fun `a key exchange still in progress keeps the login pending`() {
        session.keyExchange = KeyExchangeStatus.Pending
        assertEquals(LoginStatus.Pending, login.advance())
        assertFalse(session.isOnlyPublicKeyAuthAllowed)
    }

    @Test
    fun `a failed key exchange fails the login and is logged`() {
        session.keyExchange = KeyExchangeStatus.Failed("no common algorithm")
        assertEquals(LoginStatus.Failed, login.advance())
        assertEquals(listOf("kex error: no common algorithm"), logged())
    }

    @Test
    fun `after the key exchange only public keys are offered`() {
        login.advance()
        assertTrue(session.isOnlyPublicKeyAuthAllowed)
    }

    @Test
    fun `a probe is answered by asking for a signature`() {
        clientSends(ClientRequest.PublicKeyAuth.Probe)
        assertEquals(LoginStatus.Pending, login.advance())
        assertEquals(listOf(Answer.SIGNATURE_ASKED), session.answers)
    }

    @Test
    fun `a signed key authenticates the user and is logged with the clean nick`() {
        clientSends(signedBy("* alice"))
        login.advance()
        assertEquals(listOf(Answer.AUTH_ACCEPTED), session.answers)
        val line = logged().single()
        assertTrue(line.endsWith(";Connect;alice;$FINGERPRINT"), line)
    }

    @Test
    fun `an unverified key is refused`() {
        clientSends(ClientRequest.PublicKeyAuth.Unverified)
        assertEquals(LoginStatus.Pending, login.advance())
        assertEquals(listOf(Answer.REFUSED), session.answers)
    }

    @Test
    fun `an unreadable key fails the login`() {
        clientSends(ClientRequest.PublicKeyAuth.Unreadable)
        assertEquals(LoginStatus.Failed, login.advance())
    }

    @Test
    fun `too many public key requests drop the client`() {
        repeat(MAX_AUTH_REQUESTS) { clientSends(ClientRequest.PublicKeyAuth.Probe) }
        assertEquals(LoginStatus.Pending, advanceAll(), "at the limit")
        clientSends(ClientRequest.PublicKeyAuth.Probe)
        assertEquals(LoginStatus.Dropped(DropReason.TOO_MANY_AUTH_REQUESTS), advanceAll())
    }

    @Test
    fun `other ways to authenticate are refused without counting towards the limit`() {
        repeat(MAX_AUTH_REQUESTS + 1) { clientSends(ClientRequest.OtherAuth) }
        clientSends(signedBy("alice"))
        assertEquals(LoginStatus.Pending, advanceAll())
        assertEquals(List(MAX_AUTH_REQUESTS + 1) { Answer.REFUSED } + Answer.AUTH_ACCEPTED, session.answers)
    }

    @Test
    fun `requests out of turn are refused`() {
        clientSends(ClientRequest.SessionChannel) // before the auth
        clientSends(signedBy("alice"), ClientRequest.Shell) // before the channel
        clientSends(ClientRequest.SessionChannel, ClientRequest.Other) // a pty instead of the shell
        assertEquals(LoginStatus.Pending, login.advance())
        assertEquals(
            listOf(Answer.REFUSED, Answer.AUTH_ACCEPTED, Answer.REFUSED, Answer.CHANNEL_ACCEPTED, Answer.REFUSED),
            session.answers,
        )
    }

    @Test
    fun `a valid name gets the channel and its clean nick`() {
        clientSends(signedBy("* alice"), ClientRequest.SessionChannel, ClientRequest.Shell)
        val status = login.advance()
        assertTrue(status is LoginStatus.Ready, "$status")
        assertSame<ClientChannel?>(session.channel, status.channel)
        assertEquals("alice", status.nick)
        assertEquals(FINGERPRINT, status.fingerprint)
        assertEquals(Answer.SHELL_ACCEPTED, session.answers.last())
    }

    @Test
    fun `an invalid name is told why and dropped`() {
        clientSends(signedBy("ali\u0007ce"), ClientRequest.SessionChannel, ClientRequest.Shell)
        assertEquals(LoginStatus.Dropped(DropReason.INVALID_NAME), login.advance())
        val channel = session.channel!!
        assertTrue(channel.takeSentText().contains(DropReason.INVALID_NAME.userMessage!!))
        assertEquals(1, channel.exitStatus)
    }

    @Test
    fun `a channel that can't be opened fails the login`() {
        session.channel = null
        clientSends(signedBy("alice"), ClientRequest.SessionChannel)
        assertEquals(LoginStatus.Failed, login.advance())
    }

    @Test
    fun `a login that takes too long drops the client`() {
        now = LOGIN_TIMEOUT - 1.seconds
        assertEquals(LoginStatus.Pending, login.advance(), "before the timeout")
        now = LOGIN_TIMEOUT
        assertEquals(LoginStatus.Dropped(DropReason.LOGIN_TIMEOUT), login.advance())
    }

    @Test
    fun `a burst of requests is served over several rounds`() {
        repeat(MAX_SSH_MESSAGES_PER_ROUND + 1) { clientSends(ClientRequest.OtherAuth) }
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
