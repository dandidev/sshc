package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.SshEvent
import io.github.dandidev.sshc.ssh.WAIT_WITHOUT_LIMIT
import io.github.dandidev.sshc.ssh.internal.FakeSshSession.Answer
import io.github.dandidev.sshc.ssh.takeLogged
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val ALICE_ADDRESS = "203.0.113.7:50001"
private const val BOB_ADDRESS = "203.0.113.8:50002"
private const val MAX_CONNECTIONS = 2

/** The logins in progress, round by round, against fake sessions: what the program sees of them. */
class ConnectionTableTest {
    private var now = Duration.ZERO
    private val waiting = ArrayDeque<SshSession>()
    private val logLines = mutableListOf<String>()
    private val connections = ConnectionTable({ waiting.removeFirstOrNull() }, MAX_CONNECTIONS, { now })

    // How long the server would wait if the program let it wait without a limit.
    private fun waitMs() = connections.shortenedTimeoutMs(WAIT_WITHOUT_LIMIT)

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    // The lines logged since the test began that tell of a login ending without a client.
    private fun endings(): List<String> {
        logLines += takeLogged()
        return logLines.filter { " - login " in it }
    }

    // A client that sends everything a login needs at once, once its key exchange is done, which takes
    // more than the round it's accepted in.
    private fun loggingIn(username: String, clientAddress: String) = FakeSshSession(clientAddress).apply {
        keyExchange = KeyExchangeStatus.Pending
        requests += SshRequest.PublicKeyAuth.SignedKey(username(username), "SHA256:$username")
        requests += SshRequest.SessionChannel
        requests += SshRequest.ShellRequest
    }

    // Accepts [session] in one round and finishes its login in the next, returning the events of that round.
    private fun logInWithEvents(session: FakeSshSession): List<SshEvent> {
        waiting += session
        connections.takeEvents()
        session.keyExchange = KeyExchangeStatus.Done
        return connections.takeEvents()
    }

    private fun logIn(session: FakeSshSession): ClientConnection =
        logInWithEvents(session).filterIsInstance<SshEvent.LoggedIn>().single().client

    @Test
    fun `a client whose connection ended is reported once and the others are not`() {
        val aliceSession = loggingIn("alice", ALICE_ADDRESS)
        val alice = logIn(aliceSession)
        logIn(loggingIn("bob", BOB_ADDRESS))
        aliceSession.isConnected = false
        aliceSession.lastError = "Socket error: disconnected"
        assertEquals(listOf<SshEvent>(SshEvent.Ended(alice, "Socket error: disconnected")), connections.takeEvents())
        assertEquals(emptyList(), connections.takeEvents(), "reported again")
    }

    @Test
    fun `what the handed-over clients did comes before the logins that finish`() {
        val aliceSession = loggingIn("alice", ALICE_ADDRESS)
        val alice = logIn(aliceSession)
        val bobSession = loggingIn("bob", BOB_ADDRESS)
        waiting += bobSession
        connections.takeEvents()
        bobSession.keyExchange = KeyExchangeStatus.Done
        aliceSession.channel!!.events.onEof()
        val events = connections.takeEvents()
        assertEquals(alice, events.first().client)
        assertTrue(events.last() is SshEvent.LoggedIn, "$events")
    }

    @Test
    fun `a client with something to report ends the wait at once`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        logIn(session)
        session.channel!!.events.onData("hello\r".encodeToByteArray())
        assertEquals(0, waitMs())
        connections.takeEvents()
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs())
    }

    @Test
    fun `the output of every handed-over client is sent`() {
        val aliceSession = loggingIn("alice", ALICE_ADDRESS)
        val bobSession = loggingIn("bob", BOB_ADDRESS)
        val alice = logIn(aliceSession)
        val bob = logIn(bobSession)
        alice.queue("to alice".encodeToByteArray())
        bob.queue("to bob".encodeToByteArray())
        connections.flush()
        assertEquals("to alice", aliceSession.channel!!.takeSentText())
        assertEquals("to bob", bobSession.channel!!.takeSentText())
    }

    @Test
    fun `with nothing running out the wait is as long as asked`() {
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs())
        assertEquals(500, connections.shortenedTimeoutMs(500))
    }

    @Test
    fun `a login in progress ends the wait the slack after its time limit`() {
        now += 5.seconds
        waiting += probing(ALICE_ADDRESS)
        connections.takeEvents()
        assertEquals(millisOf(LOGIN_TIMEOUT + WAKE_SLACK), waitMs())
    }

    @Test
    fun `a shorter wait asked for stays as it is`() {
        waiting += probing(ALICE_ADDRESS)
        connections.takeEvents()
        assertEquals(500, connections.shortenedTimeoutMs(500))
    }

    @Test
    fun `a part of a millisecond is waited as a whole one`() {
        waiting += probing(ALICE_ADDRESS)
        connections.takeEvents()
        now = 500.microseconds
        assertEquals(millisOf(LOGIN_TIMEOUT + WAKE_SLACK), waitMs())
    }

    @Test
    fun `a time that has passed is not waited for`() {
        waiting += probing(ALICE_ADDRESS)
        connections.takeEvents()
        now = LOGIN_TIMEOUT + WAKE_SLACK + 1.seconds
        assertEquals(0, waitMs())
    }

    @Test
    fun `a grace that runs out before a login limit is waited for first`() {
        val alice = logIn(loggingIn("alice", ALICE_ADDRESS))
        waiting += probing(BOB_ADDRESS)
        connections.takeEvents()
        now += 1.seconds
        alice.closeGracefully(0)
        assertEquals(millisOf(QUIT_GRACE + WAKE_SLACK), waitMs())
    }

    @Test
    fun `a client whose grace ran out holds up no wait once signalled`() {
        val alice = logIn(loggingIn("alice", ALICE_ADDRESS))
        alice.closeGracefully(0)
        now += QUIT_GRACE + WAKE_SLACK
        assertEquals(0, waitMs(), "before the signal")
        connections.takeEvents()
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs())
    }

    @Test
    fun `logins whose limits are close together end in one wake`() {
        waiting += probing(ALICE_ADDRESS)
        connections.takeEvents()
        now += 3.milliseconds
        waiting += probing(BOB_ADDRESS)
        connections.takeEvents()
        now += waitMs().milliseconds
        connections.takeEvents()
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs(), "a login is still waiting")
    }

    @Test
    fun `a client dropped for the limit holds up no wait`() {
        logIn(loggingIn("alice", ALICE_ADDRESS))
        logIn(loggingIn("bob", BOB_ADDRESS))
        waiting += probing("203.0.113.9:50003")
        connections.takeEvents()
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs())
    }

    @Test
    fun `a login with more to do ends the wait at once`() {
        val client = FakeSshSession(ALICE_ADDRESS)
        repeat(2 * MAX_REQUESTS_PER_STEP + 1) { client.requests += SshRequest.Other }
        waiting += client
        connections.takeEvents()
        assertEquals(0, waitMs())
    }

    private fun millisOf(duration: Duration) = duration.inWholeMilliseconds.toInt()

    // A client that has only just started.
    private fun probing(clientAddress: String) = FakeSshSession(clientAddress).apply { requests += SshRequest.PublicKeyAuth.KeyQuery(username("alice")) }

    @Test
    fun `a new client's login starts in the round it is accepted`() {
        val client = probing(ALICE_ADDRESS)
        waiting += client
        connections.takeEvents()
        assertEquals(listOf(Answer.SIGNATURE_ASKED), client.answers)
    }

    @Test
    fun `one client is accepted a round`() {
        waiting += probing(ALICE_ADDRESS)
        waiting += probing(BOB_ADDRESS)
        connections.takeEvents()
        assertEquals(1, waiting.size)
    }

    @Test
    fun `a client beyond the limit is dropped and logged and gets no login`() {
        logIn(loggingIn("alice", ALICE_ADDRESS))
        waiting += probing(BOB_ADDRESS)
        connections.takeEvents()
        val over = probing(BOB_ADDRESS)
        waiting += over
        connections.takeEvents()
        assertTrue(over.isClosed)
        assertEquals(emptyList(), over.answers)
        assertEquals(listOf("INFO $BOB_ADDRESS - - login dropped: too many connections"), endings())
    }

    @Test
    fun `a closed client frees its place`() {
        val alice = logIn(loggingIn("alice", ALICE_ADDRESS))
        waiting += probing(BOB_ADDRESS)
        connections.takeEvents()
        alice.closeNow()
        val next = probing(ALICE_ADDRESS)
        waiting += next
        connections.takeEvents()
        assertEquals(listOf(Answer.SIGNATURE_ASKED), next.answers)
        assertEquals(emptyList(), endings())
    }

    @Test
    fun `a login that breaks a rule is logged and closed`() {
        val client = FakeSshSession(ALICE_ADDRESS)
        waiting += client
        connections.takeEvents()
        now = LOGIN_TIMEOUT
        connections.takeEvents()
        assertEquals(listOf("INFO $ALICE_ADDRESS - - login dropped: login timeout"), endings())
        assertTrue(client.isClosed)
    }

    @Test
    fun `a login the client leaves is logged with where it ended and closed`() {
        val client = FakeSshSession(ALICE_ADDRESS)
        waiting += client
        connections.takeEvents()
        assertFalse(client.isClosed, "still logging in")
        client.isConnected = false
        connections.takeEvents()
        assertTrue(client.isClosed)
        assertEquals(listOf("INFO $ALICE_ADDRESS - - login failed: closed during login"), endings())
    }

    // A client that proves its key and then asks for nothing more.
    private fun authenticated() = FakeSshSession(ALICE_ADDRESS).apply {
        requests += SshRequest.PublicKeyAuth.SignedKey(username("alice"), "SHA256:alice")
    }

    @Test
    fun `a login that ends after the key was proven is logged with its fingerprint`() {
        val leaving = authenticated()
        waiting += leaving
        connections.takeEvents()
        leaving.isConnected = false
        connections.takeEvents()
        waiting += authenticated()
        connections.takeEvents()
        now = LOGIN_TIMEOUT
        connections.takeEvents()
        assertEquals(
            listOf(
                "INFO $ALICE_ADDRESS SHA256:alice - login failed: closed during login",
                "INFO $ALICE_ADDRESS SHA256:alice - login dropped: login timeout",
            ),
            endings(),
        )
    }

    @Test
    fun `a login that fails at its first step is logged with libssh's explanation and closed`() {
        val client = FakeSshSession(ALICE_ADDRESS).apply { keyExchange = KeyExchangeStatus.Failed("no common algorithm") }
        waiting += client
        connections.takeEvents()
        assertTrue(client.isClosed)
        assertEquals(listOf("INFO $ALICE_ADDRESS - - login failed: key exchange failed ('no common algorithm')"), endings())
    }

    @Test
    fun `an explanation that repeats the client cannot end its quotes`() {
        waiting += FakeSshSession(ALICE_ADDRESS).apply { keyExchange = KeyExchangeStatus.Failed("client [x')\n]") }
        connections.takeEvents()
        assertEquals(listOf("INFO $ALICE_ADDRESS - - login failed: key exchange failed ('client [x\\x27)\\x0a]')"), endings())
    }

    @Test
    fun `a finished login is handed over with what it established`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        val client = logIn(session)
        assertEquals("alice", client.sshUsername.toText())
        assertEquals("SHA256:alice", client.keyFingerprint)
        assertEquals(ALICE_ADDRESS, client.clientAddress)
        assertTrue(connections.takeEvents().none { it is SshEvent.LoggedIn }, "handed over once")
    }

    @Test
    fun `a handed-over client's waiting bytes are read before it joins the shared wait`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        val channel = session.channel!!
        channel.waiting += "hello\r".encodeToByteArray()
        var wasReadBeforeJoining = false
        channel.onRead = { if (channel.waiting.isNotEmpty()) wasReadBeforeJoining = !session.hasJoinedWatcher }
        val events = logInWithEvents(session)
        assertTrue(wasReadBeforeJoining)
        assertTrue(session.hasJoinedWatcher)
        assertTrue(events.first() is SshEvent.LoggedIn, "$events")
        val received = events.filterIsInstance<SshEvent.Received>().single()
        assertEquals("hello\r", received.chunks.single().decodeToString())
    }

    @Test
    fun `more login work is reported after a burst`() {
        val client = FakeSshSession(ALICE_ADDRESS)
        repeat(2 * MAX_REQUESTS_PER_STEP + 1) { client.requests += SshRequest.Other }
        waiting += client
        connections.takeEvents()
        assertTrue(connections.hasMoreWork)
        connections.takeEvents()
        assertFalse(connections.hasMoreWork)
    }

    @Test
    fun `closing closes the logins in progress and leaves the handed-over clients to the program`() {
        val handedOver = loggingIn("alice", ALICE_ADDRESS)
        logIn(handedOver)
        val inProgress = probing(BOB_ADDRESS)
        waiting += inProgress
        connections.takeEvents()
        connections.close()
        assertTrue(inProgress.isClosed)
        assertFalse(handedOver.isClosed)
    }
}
