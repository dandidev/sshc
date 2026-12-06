@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.behaviour.SocketPair
import io.github.dandidev.sshc.ssh.behaviour.createTempDirectory
import io.github.dandidev.sshc.ssh.behaviour.freePort
import io.github.dandidev.sshc.ssh.behaviour.writeHostKey
import io.github.dandidev.sshc.ssh.internal.FakeSshSession.Answer
import io.github.dandidev.sshc.ssh.takeLogged
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.rmdir
import platform.posix.unlink

private const val ALICE_ADDRESS = "203.0.113.7:50001"
private const val BOB_ADDRESS = "203.0.113.8:50002"
private const val MAX_CONNECTIONS = 2

/**
 * The server round by round, with its handlers, against fake sessions: what comes out of it. It listens on a port of
 * its own, which nobody connects to.
 */
class LibSshServerRoundTest {
    private var now = Duration.ZERO
    private val waiting = ArrayDeque<SshSession>()
    private val logLines = mutableListOf<String>()
    private val directory = createTempDirectory()
    private val hostKey = "$directory/hostkey".also { writeHostKey(it) }
    private val wake = SocketPair()
    private val server = object : LibSshServer(freePort().toString(), hostKey, MAX_CONNECTIONS, listOf(wake.watched), { now }) {
        override fun acceptSessionOrNull(): SshSession? = waiting.removeFirstOrNull()
    }
    private var isStopped = false

    @BeforeTest
    fun start() {
        check(server.tryStart())
    }

    @AfterTest
    fun stop() {
        if (!isStopped) server.stop()
        isStopped = true
        wake.close()
        unlink(hostKey)
        rmdir(directory)
    }

    // One round without waiting.
    private fun round(): List<ConnectionEvent> = server.awaitEvents(Duration.ZERO)

    // How long the server would wait if the program let it wait without a limit.
    private fun waitMs() = server.shortenedTimeoutMs(WAIT_WITHOUT_LIMIT)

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
    private fun logInWithEvents(session: FakeSshSession): List<ConnectionEvent> {
        waiting += session
        round()
        session.keyExchange = KeyExchangeStatus.Done
        return round()
    }

    private fun logIn(session: FakeSshSession): ClientId =
        logInWithEvents(session).filterIsInstance<ConnectionEvent.Connected>().single().clientId

    @Test
    fun `a login that is done in the round it is accepted in is reported as connected`() {
        waiting += loggingIn("alice", ALICE_ADDRESS).apply { keyExchange = KeyExchangeStatus.Done }
        val events = round()
        assertEquals(listOf("alice"), events.filterIsInstance<ConnectionEvent.Connected>().map { it.client.username.toString() })
    }

    @Test
    fun `a client whose connection ended is reported once and the others are not`() {
        val aliceSession = loggingIn("alice", ALICE_ADDRESS)
        val alice = logIn(aliceSession)
        logIn(loggingIn("bob", BOB_ADDRESS))
        aliceSession.isConnected = false
        aliceSession.lastError = "Socket error: disconnected"
        assertEquals(listOf<ConnectionEvent>(ConnectionEvent.Ended(alice, "Socket error: disconnected")), round())
        assertEquals(emptyList(), round(), "reported again")
    }

    @Test
    fun `what the handed-over clients did comes before the logins that finish`() {
        val aliceSession = loggingIn("alice", ALICE_ADDRESS)
        val alice = logIn(aliceSession)
        val bobSession = loggingIn("bob", BOB_ADDRESS)
        waiting += bobSession
        round()
        bobSession.keyExchange = KeyExchangeStatus.Done
        aliceSession.channel!!.events.onEof()
        val events = round()
        assertEquals(alice, events.first().clientId)
        assertTrue(events.last() is ConnectionEvent.Connected, "$events")
    }

    @Test
    fun `a client with something to report ends the wait at once`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        logIn(session)
        session.channel!!.events.onData("hello\r".encodeToByteArray())
        assertEquals(0, waitMs())
        round()
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs())
    }

    @Test
    fun `the output of every handed-over client is sent`() {
        val aliceSession = loggingIn("alice", ALICE_ADDRESS)
        val bobSession = loggingIn("bob", BOB_ADDRESS)
        val alice = logIn(aliceSession)
        val bob = logIn(bobSession)
        server.send(alice, "to alice".encodeToByteArray())
        server.send(bob, "to bob".encodeToByteArray())
        round()
        assertEquals("to alice", aliceSession.channel!!.takeSentText())
        assertEquals("to bob", bobSession.channel!!.takeSentText())
    }

    @Test
    fun `a window that opens during another client's send ends the next wait and lets the waiting output go`() {
        val aliceSession = loggingIn("alice", ALICE_ADDRESS)
        val bobSession = loggingIn("bob", BOB_ADDRESS)
        val alice = logIn(aliceSession)
        val bob = logIn(bobSession)
        val aliceChannel = aliceSession.channel!!
        aliceChannel.windowBytes = 0
        server.send(alice, "to alice".encodeToByteArray())
        server.send(bob, "to bob".encodeToByteArray())
        // Alice has had her turn by the time Bob's send runs the poll that finds her window open.
        bobSession.channel!!.onSend = {
            aliceChannel.windowBytes = Int.MAX_VALUE
            aliceChannel.events.onWindowOpen()
        }
        round()
        bobSession.channel!!.onSend = {}
        assertEquals("", aliceChannel.takeSentText(), "sent in the round before")
        assertEquals(0, waitMs())
        round()
        assertEquals("to alice", aliceChannel.takeSentText())
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs(), "nothing left to send")
    }

    @Test
    fun `a window that opens with nothing waiting holds up no wait`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        logIn(session)
        session.channel!!.events.onWindowOpen()
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs())
    }

    @Test
    fun `a window reported open that takes nothing holds up one wait only`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        val alice = logIn(session)
        val channel = session.channel!!
        channel.windowBytes = 0
        server.send(alice, "to alice".encodeToByteArray())
        round()
        channel.events.onWindowOpen()
        assertEquals(0, waitMs())
        round()
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs())
    }

    @Test
    fun `with nothing running out the wait is as long as asked`() {
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs())
        assertEquals(500, server.shortenedTimeoutMs(500))
    }

    @Test
    fun `a login in progress ends the wait the slack after its time limit`() {
        now += 5.seconds
        waiting += probing(ALICE_ADDRESS)
        round()
        assertEquals(millisOf(LOGIN_TIMEOUT + WAKE_SLACK), waitMs())
    }

    @Test
    fun `a shorter wait asked for stays as it is`() {
        waiting += probing(ALICE_ADDRESS)
        round()
        assertEquals(500, server.shortenedTimeoutMs(500))
    }

    @Test
    fun `a part of a millisecond is waited as a whole one`() {
        waiting += probing(ALICE_ADDRESS)
        round()
        now = 500.microseconds
        assertEquals(millisOf(LOGIN_TIMEOUT + WAKE_SLACK), waitMs())
    }

    @Test
    fun `a time that has passed is not waited for`() {
        waiting += probing(ALICE_ADDRESS)
        round()
        now = LOGIN_TIMEOUT + WAKE_SLACK + 1.seconds
        assertEquals(0, waitMs())
    }

    @Test
    fun `a client that ended is reported once and frees its place with nothing left to close`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        val alice = logIn(session)
        waiting += probing(BOB_ADDRESS)
        round()
        session.isConnected = false
        assertEquals(listOf(alice), round().filterIsInstance<ConnectionEvent.Ended>().map { it.clientId })
        assertTrue(session.isClosed)
        assertEquals(emptyList(), round())
        val next = probing(ALICE_ADDRESS)
        waiting += next
        round()
        assertEquals(listOf(Answer.SIGNATURE_ASKED), next.answers)
    }

    @Test
    fun `logins whose limits are close together end in one wake`() {
        waiting += probing(ALICE_ADDRESS)
        round()
        now += 3.milliseconds
        waiting += probing(BOB_ADDRESS)
        round()
        now += waitMs().milliseconds
        round()
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs(), "a login is still waiting")
    }

    @Test
    fun `a client dropped for the limit holds up no wait`() {
        logIn(loggingIn("alice", ALICE_ADDRESS))
        logIn(loggingIn("bob", BOB_ADDRESS))
        waiting += probing("203.0.113.9:50003")
        round()
        assertEquals(WAIT_WITHOUT_LIMIT, waitMs())
    }

    @Test
    fun `a login with more to do ends the wait at once`() {
        val client = FakeSshSession(ALICE_ADDRESS)
        repeat(MAX_REQUESTS_PER_STEP + 1) { client.requests += SshRequest.Other }
        waiting += client
        round()
        assertEquals(0, waitMs())
    }

    private fun millisOf(duration: Duration) = duration.inWholeMilliseconds.toInt()

    // A client that has only just started.
    private fun probing(clientAddress: String) = FakeSshSession(clientAddress).apply { requests += SshRequest.PublicKeyAuth.KeyQuery(username("alice")) }

    @Test
    fun `a new client's login starts in the round it is accepted`() {
        val client = probing(ALICE_ADDRESS)
        waiting += client
        round()
        assertEquals(listOf(Answer.SIGNATURE_ASKED), client.answers)
    }

    @Test
    fun `one client is accepted a round`() {
        waiting += probing(ALICE_ADDRESS)
        waiting += probing(BOB_ADDRESS)
        round()
        assertEquals(1, waiting.size)
    }

    @Test
    fun `a client beyond the limit is dropped and logged and gets no login`() {
        logIn(loggingIn("alice", ALICE_ADDRESS))
        waiting += probing(BOB_ADDRESS)
        round()
        val over = probing(BOB_ADDRESS)
        waiting += over
        round()
        assertTrue(over.isClosed)
        assertEquals(emptyList(), over.answers)
        assertEquals(listOf("INFO $BOB_ADDRESS - - login dropped: too many connections"), endings())
    }

    @Test
    fun `a closed client frees its place`() {
        val alice = logIn(loggingIn("alice", ALICE_ADDRESS))
        waiting += probing(BOB_ADDRESS)
        round()
        server.closeNow(alice)
        val next = probing(ALICE_ADDRESS)
        waiting += next
        round()
        assertEquals(listOf(Answer.SIGNATURE_ASKED), next.answers)
        assertEquals(emptyList(), endings())
    }

    @Test
    fun `a login that breaks a rule is logged and closed`() {
        val client = FakeSshSession(ALICE_ADDRESS)
        waiting += client
        round()
        now = LOGIN_TIMEOUT
        round()
        assertEquals(listOf("INFO $ALICE_ADDRESS - - login dropped: login timeout"), endings())
        assertTrue(client.isClosed)
    }

    @Test
    fun `a login the client leaves is logged with where it ended and closed`() {
        val client = FakeSshSession(ALICE_ADDRESS)
        waiting += client
        round()
        assertFalse(client.isClosed, "still logging in")
        client.isConnected = false
        round()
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
        round()
        leaving.isConnected = false
        round()
        waiting += authenticated()
        round()
        now = LOGIN_TIMEOUT
        round()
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
        round()
        assertTrue(client.isClosed)
        assertEquals(listOf("INFO $ALICE_ADDRESS - - login failed: key exchange failed ('no common algorithm')"), endings())
    }

    @Test
    fun `an explanation that repeats the client cannot end its quotes`() {
        waiting += FakeSshSession(ALICE_ADDRESS).apply { keyExchange = KeyExchangeStatus.Failed("client [x')\n]") }
        round()
        assertEquals(listOf("INFO $ALICE_ADDRESS - - login failed: key exchange failed ('client [x\\x27)\\x0a]')"), endings())
    }

    @Test
    fun `a finished login is handed over with what it established`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        val client = logInWithEvents(session).filterIsInstance<ConnectionEvent.Connected>().single().client
        assertEquals("alice", client.username.toString())
        assertEquals("SHA256:alice", client.keyFingerprint)
        assertEquals("alice", client.shortKeyFingerprint)
        assertEquals(ALICE_ADDRESS, client.address)
        assertTrue(round().none { it is ConnectionEvent.Connected }, "handed over once")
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
        assertTrue(events.first() is ConnectionEvent.Connected, "$events")
        val received = events.filterIsInstance<ConnectionEvent.Received>().single()
        assertEquals("hello\r", received.chunks.single().decodeToString())
    }

    @Test
    fun `after a burst the wait ends at once until the login has caught up`() {
        val client = FakeSshSession(ALICE_ADDRESS)
        repeat(MAX_REQUESTS_PER_STEP + 1) { client.requests += SshRequest.Other }
        waiting += client
        round()
        assertEquals(0, waitMs(), "more to do")
        round()
        assertNotEquals(0, waitMs())
    }

    @Test
    fun `stopping closes the logins in progress and leaves the handed-over clients to the program`() {
        val handedOver = loggingIn("alice", ALICE_ADDRESS)
        logIn(handedOver)
        val inProgress = probing(BOB_ADDRESS)
        waiting += inProgress
        round()
        server.stop()
        isStopped = true
        assertTrue(inProgress.isClosed)
        assertFalse(handedOver.isClosed)
    }

    // Everything that can be done to a client, then a round.
    private fun actOn(client: ClientId) {
        server.send(client, "late".encodeToByteArray())
        server.closeNow(client, 1)
        round()
    }

    @Test
    fun `a call naming a closed client does nothing`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        val alice = logIn(session)
        server.closeNow(alice)
        actOn(alice)
        assertEquals("", session.channel!!.takeSentText())
        assertNull(session.channel!!.exitStatus)
    }

    @Test
    fun `a call naming an unknown client leaves the others alone`() {
        val session = loggingIn("alice", ALICE_ADDRESS)
        logIn(session)
        actOn(ClientId(Long.MAX_VALUE))
        assertEquals("", session.channel!!.takeSentText())
        assertNull(session.channel!!.exitStatus)
        assertFalse(session.isClosed)
    }
}
