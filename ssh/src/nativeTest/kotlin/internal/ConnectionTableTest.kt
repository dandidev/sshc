package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginRejection
import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.internal.FakeSshSession.Answer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val ALICE_IP = "203.0.113.7"
private const val BOB_IP = "203.0.113.8"
private const val MAX_CONNECTIONS = 2

/** The logins in progress, round by round, against fake sessions: what the program sees of them. */
class ConnectionTableTest {
    private var now = Duration.ZERO
    private val waiting = ArrayDeque<SshSession>()
    private val events = FakeLoginListener()
    private val wakes = mutableListOf<Duration>()
    private val connections = ConnectionTable({ waiting.removeFirstOrNull() }, MAX_CONNECTIONS, events, { now }, { wakes += it })

    // A client that sends everything a login needs at once, once its key exchange is done, which takes
    // more than the round it's accepted in.
    private fun loggingIn(username: String, clientIp: String) = FakeSshSession(clientIp).apply {
        keyExchange = KeyExchangeStatus.Pending
        requests += SshRequest.PublicKeyAuth.SignedKey(username, "SHA256:$username")
        requests += SshRequest.SessionChannel
        requests += SshRequest.ShellRequest
    }

    // Accepts [session] in one round and finishes its login in the next.
    private fun logIn(session: FakeSshSession): ClientConnection {
        waiting += session
        connections.processLogins()
        session.keyExchange = KeyExchangeStatus.Done
        return connections.processLogins().single()
    }

    @Test
    fun `a client whose connection ended is signalled and the others are not`() {
        val aliceSession = loggingIn("alice", ALICE_IP)
        val alice = logIn(aliceSession)
        val bob = logIn(loggingIn("bob", BOB_IP))
        var aliceSignals = 0
        var bobSignals = 0
        alice.notifyOnActivity { aliceSignals++ }
        bob.notifyOnActivity { bobSignals++ }
        aliceSession.isConnected = false
        connections.processLogins()
        assertEquals(1, aliceSignals)
        assertEquals(0, bobSignals)
    }

    @Test
    fun `a login in progress asks for a wake when its time limit runs out`() {
        now += 5.seconds
        waiting += probing(ALICE_IP)
        connections.processLogins()
        assertEquals(listOf(now + LOGIN_TIMEOUT), wakes)
    }

    @Test
    fun `a client dropped for the limit asks for no wake`() {
        logIn(loggingIn("alice", ALICE_IP))
        waiting += probing(BOB_IP)
        connections.processLogins()
        wakes.clear()
        waiting += probing(BOB_IP)
        connections.processLogins()
        assertEquals(emptyList(), wakes)
    }

    // A client that has only just started.
    private fun probing(clientIp: String) = FakeSshSession(clientIp).apply { requests += SshRequest.PublicKeyAuth.KeyQuery }

    @Test
    fun `a new client's login starts in the round it is accepted`() {
        val client = probing(ALICE_IP)
        waiting += client
        connections.processLogins()
        assertEquals(listOf(Answer.SIGNATURE_ASKED), client.answers)
    }

    @Test
    fun `one client is accepted a round`() {
        waiting += probing(ALICE_IP)
        waiting += probing(BOB_IP)
        connections.processLogins()
        assertEquals(1, waiting.size)
    }

    @Test
    fun `a client beyond the limit is dropped and reported and gets no login`() {
        logIn(loggingIn("alice", ALICE_IP))
        waiting += probing(BOB_IP)
        connections.processLogins()
        val over = probing(BOB_IP)
        waiting += over
        connections.processLogins()
        assertTrue(over.isClosed)
        assertEquals(emptyList(), over.answers)
        assertEquals(listOf(LoginRejection.TOO_MANY_CONNECTIONS), events.drops)
    }

    @Test
    fun `a closed client frees its place`() {
        val alice = logIn(loggingIn("alice", ALICE_IP))
        waiting += probing(BOB_IP)
        connections.processLogins()
        alice.closeNow()
        val next = probing(ALICE_IP)
        waiting += next
        connections.processLogins()
        assertEquals(listOf(Answer.SIGNATURE_ASKED), next.answers)
        assertEquals(emptyList(), events.drops)
    }

    @Test
    fun `a login that breaks a rule is reported and closed`() {
        val client = FakeSshSession(ALICE_IP)
        waiting += client
        connections.processLogins()
        now = LOGIN_TIMEOUT
        connections.processLogins()
        assertEquals(listOf(LoginRejection.LOGIN_TIMEOUT), events.drops)
        assertTrue(client.isClosed)
    }

    @Test
    fun `a failed login is closed without a report`() {
        val client = FakeSshSession(ALICE_IP).apply { keyExchange = KeyExchangeStatus.Pending }
        waiting += client
        connections.processLogins()
        assertFalse(client.isClosed, "still exchanging keys")
        client.isConnected = false
        connections.processLogins()
        assertTrue(client.isClosed)
        assertEquals(emptyList(), events.drops)
    }

    @Test
    fun `a finished login is handed over with what it established`() {
        val session = loggingIn("alice", ALICE_IP)
        val client = logIn(session)
        assertEquals("alice", client.sshUsername)
        assertEquals("SHA256:alice", client.keyFingerprint)
        assertEquals(ALICE_IP, client.ipAddress)
        assertTrue(connections.processLogins().isEmpty(), "handed over once")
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
        assertEquals("hello\r", client.takeReceived().chunks.single().decodeToString())
    }

    @Test
    fun `more login work is reported after a burst`() {
        val client = FakeSshSession(ALICE_IP)
        repeat(2 * MAX_REQUESTS_PER_STEP + 1) { client.requests += SshRequest.OtherAuthMethod }
        waiting += client
        connections.processLogins()
        assertTrue(connections.hasMoreWork)
        connections.processLogins()
        assertFalse(connections.hasMoreWork)
    }

    @Test
    fun `closing closes the logins in progress and leaves the handed-over clients to the program`() {
        val handedOver = loggingIn("alice", ALICE_IP)
        logIn(handedOver)
        val inProgress = probing(BOB_IP)
        waiting += inProgress
        connections.processLogins()
        connections.close()
        assertTrue(inProgress.isClosed)
        assertFalse(handedOver.isClosed)
    }
}
