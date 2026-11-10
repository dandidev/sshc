package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.ssh.internal.FakeServerEvents.ConnectRequest
import io.github.dandidev.sshc.ssh.internal.FakeSshSession.Answer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

private const val ALICE_IP = "203.0.113.7"
private const val BOB_IP = "203.0.113.8"

/** The logins in progress, round by round, against fake sessions: what the program sees of them. */
class LoginsTest {
    private var now = Duration.ZERO
    private val waiting = ArrayDeque<SshSession>()
    private val events = FakeServerEvents()
    private val logins = Logins({ waiting.removeFirstOrNull() }, events, { now })

    // A client that sends everything a login needs at once, once its key exchange is done, which takes
    // more than the round it's accepted in.
    private fun loggingIn(username: String, clientIp: String) = FakeSshSession(clientIp).apply {
        keyExchange = KeyExchangeStatus.Pending
        requests += SshRequest.PublicKeyAuth.Signed(username, "SHA256:$username")
        requests += SshRequest.SessionChannel
        requests += SshRequest.Shell
    }

    // Accepts [session] in one round and finishes its login in the next.
    private fun logIn(session: FakeSshSession): SshClient {
        waiting += session
        logins.advance()
        session.keyExchange = KeyExchangeStatus.Done
        return logins.advance().single()
    }

    // A client that has only just started.
    private fun probing(clientIp: String) = FakeSshSession(clientIp).apply { requests += SshRequest.PublicKeyAuth.Probe }

    @Test
    fun `a new client's login starts in the round it is accepted`() {
        val client = probing(ALICE_IP)
        waiting += client
        logins.advance()
        assertEquals(listOf(Answer.SIGNATURE_ASKED), client.answers)
    }

    @Test
    fun `one client is accepted a round`() {
        waiting += probing(ALICE_IP)
        waiting += probing(BOB_IP)
        logins.advance()
        assertEquals(1, waiting.size)
    }

    @Test
    fun `the program is asked with every open connection counted until it is closed`() {
        val alice = logIn(loggingIn("alice", ALICE_IP))
        waiting += probing(ALICE_IP)
        logins.advance()
        assertEquals(ConnectRequest(ALICE_IP, connectionsFromIp = 1, totalConnections = 1), events.connectRequests.last())
        waiting += probing(BOB_IP)
        logins.advance()
        assertEquals(ConnectRequest(BOB_IP, connectionsFromIp = 0, totalConnections = 2), events.connectRequests.last())
        alice.close()
        waiting += probing(ALICE_IP)
        logins.advance()
        assertEquals(ConnectRequest(ALICE_IP, connectionsFromIp = 1, totalConnections = 2), events.connectRequests.last())
    }

    @Test
    fun `a client the program refuses is closed and gets no login`() {
        events.isConnectAllowed = false
        val client = probing(ALICE_IP)
        waiting += client
        logins.advance()
        assertTrue(client.isClosed)
        assertEquals(emptyList(), client.answers)
    }

    @Test
    fun `a login that breaks a rule is reported and closed`() {
        val client = FakeSshSession(ALICE_IP)
        waiting += client
        logins.advance()
        now = LOGIN_TIMEOUT
        logins.advance()
        assertEquals(listOf(LoginDropReason.LOGIN_TIMEOUT), events.drops)
        assertTrue(client.isClosed)
    }

    @Test
    fun `a failed login is closed without a report`() {
        val client = FakeSshSession(ALICE_IP).apply { keyExchange = KeyExchangeStatus.Pending }
        waiting += client
        logins.advance()
        assertFalse(client.isClosed, "still exchanging keys")
        client.isConnected = false
        logins.advance()
        assertTrue(client.isClosed)
        assertEquals(emptyList(), events.drops)
    }

    @Test
    fun `a finished login is handed over with what it established`() {
        val session = loggingIn("alice", ALICE_IP)
        val client = logIn(session)
        assertEquals("alice", client.username)
        assertEquals("SHA256:alice", client.fingerprint)
        assertEquals(ALICE_IP, client.clientIp)
        assertTrue(logins.advance().isEmpty(), "handed over once")
    }

    @Test
    fun `a handed-over client's waiting bytes are read before it joins the shared wait`() {
        val session = loggingIn("alice", ALICE_IP)
        val channel = session.channel!!
        channel.waiting += "hello\r".encodeToByteArray()
        var wasReadBeforeJoining = false
        channel.onRead = { if (channel.waiting.isNotEmpty()) wasReadBeforeJoining = !session.hasJoinedWatcher }
        val client = logIn(session)
        assertTrue(wasReadBeforeJoining)
        assertTrue(session.hasJoinedWatcher)
        assertEquals("hello\r", client.takeInput().bytes.single().decodeToString())
    }

    @Test
    fun `more login work is reported after a burst`() {
        val client = FakeSshSession(ALICE_IP)
        repeat(2 * MAX_SSH_MESSAGES_PER_ROUND + 1) { client.requests += SshRequest.OtherAuth }
        waiting += client
        logins.advance()
        assertTrue(logins.hasMoreWork)
        logins.advance()
        assertFalse(logins.hasMoreWork)
    }

    @Test
    fun `closing closes the logins in progress and leaves the handed-over clients to the program`() {
        val handedOver = loggingIn("alice", ALICE_IP)
        logIn(handedOver)
        val inProgress = probing(BOB_IP)
        waiting += inProgress
        logins.advance()
        logins.close()
        assertTrue(inProgress.isClosed)
        assertFalse(handedOver.isClosed)
    }
}
