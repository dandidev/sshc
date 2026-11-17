package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.ClientOverflow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

// What the reactor passes to wait without a limit.
private const val NO_LIMIT = -1

/** The event loop round by round, against a fake server: no libssh, no sockets, no timing. */
class EventLoopTest {
    private val server = FakeSshServer()
    private val logLines = mutableListOf<String>()
    private val logQueue = LogQueue(output = { logLines += it })
    private var now = Duration.ZERO
    private val grace = 30.seconds

    private fun run(lostGrace: Duration = Duration.ZERO) {
        val eventLoop = EventLoop(
            server, logQueue,
            clock = { now },
            lostGrace = lostGrace,
            tryConsumeShutdownRequest = server::tryConsumeShutdownRequest,
        )
        eventLoop.run()
    }

    private fun logged(): List<String> {
        logQueue.close()
        runBlocking { logQueue.drain() }
        return logLines
    }

    @Test
    fun `a client whose login is done joins the chat in that round`() {
        val alice = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice }
        server.rounds += { assertTrue("Welcome" in alice.takeSentText(), "welcomed in the first round") }
        run()
        assertTrue(alice.isListenedTo)
    }

    @Test
    fun `a client with a name the chat refuses is told why and dropped`() {
        val hostile = FakeSshClient("ali\u0007ce", clientIp = "203.0.113.9")
        server.rounds += { server.loggedIn += hostile }
        run()
        assertTrue(hostile.takeSentText().contains(INVALID_NAME_NOTICE))
        assertEquals(1, hostile.closeStatus)
        assertTrue(hostile.isClosed)
        assertFalse(hostile.isListenedTo, "never a connection")
        assertTrue(logged().any { it.endsWith(";Drop;INVALID_NAME;203.0.113.9") }, "$logLines")
    }

    @Test
    fun `what a client sends is served in the round it arrives`() {
        val alice = FakeSshClient("alice")
        val bob = FakeSshClient("bob", clientIp = "203.0.113.8")
        server.rounds += { server.loggedIn += alice; server.loggedIn += bob }
        server.rounds += { bob.takeSentText(); alice.clientSends("hello\r") }
        server.rounds += { assertTrue("hello" in bob.takeSentText(), "bob sees it in the same round") }
        run()
    }

    @Test
    fun `a client dropped while events are delivered to it is closed in that round`() {
        val alice = FakeSshClient("alice")
        val bob = FakeSshClient("bob", clientIp = "203.0.113.8")
        server.rounds += { server.loggedIn += alice; server.loggedIn += bob }
        server.rounds += { bob.overflow = ClientOverflow.OUTPUT; alice.clientSends("hello\r") }
        server.rounds += { assertTrue(bob.isClosed, "bob stays open until something else happens to him") }
        run()
        assertTrue(logged().any { it.endsWith(";Drop;NOT_READING;203.0.113.8") }, "$logLines")
    }

    @Test
    fun `a shutdown tells the chatting users and closes every connection`() {
        val alice = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice }
        server.rounds += { alice.takeSentText() }
        run()
        assertTrue(alice.takeSentText().contains("server shutting down"))
        assertTrue(alice.isClosed)
    }

    @Test
    fun `the reactor doesn't wait while the server has more login work`() {
        server.rounds += { server.hasMoreLoginWork = true }
        server.rounds += { server.hasMoreLoginWork = false }
        server.rounds += {}
        run()
        assertEquals(listOf(NO_LIMIT, 0, NO_LIMIT), server.timeouts.take(3))
    }

    @Test
    fun `with nothing that runs out the reactor waits without a limit`() {
        server.rounds += {}
        run()
        assertEquals(NO_LIMIT, server.timeouts.first())
    }

    @Test
    fun `the reactor waits until the server's next deadline`() {
        server.nextDeadline = now + 2.seconds
        server.rounds += {}
        run()
        assertEquals(2000, server.timeouts.first())
    }

    @Test
    fun `a part of a millisecond is waited as a whole one`() {
        server.nextDeadline = now + 1500.microseconds
        server.rounds += {}
        run()
        assertEquals(2, server.timeouts.first())
    }

    @Test
    fun `a deadline that has passed is not waited for`() {
        now = 10.seconds
        server.nextDeadline = 5.seconds
        server.rounds += {}
        run()
        assertEquals(0, server.timeouts.first())
    }

    @Test
    fun `the reactor waits until the first lost connection's grace is over`() {
        val alice = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice }
        server.rounds += { alice.hasEnded = true }
        server.rounds += {}
        run(grace)
        assertEquals(grace.inWholeMilliseconds.toInt(), server.timeouts[2])
    }

    @Test
    fun `the reactor waits only until the earlier of the server's deadline and a departure`() {
        val alice = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice }
        server.rounds += { alice.hasEnded = true; server.nextDeadline = now + 2.seconds }
        server.rounds += {}
        run(grace)
        assertEquals(2000, server.timeouts[2])
    }

    @Test
    fun `a person whose connection was lost leaves when the grace is over`() {
        val alice = FakeSshClient("alice")
        val bob = FakeSshClient("bob", clientIp = "203.0.113.8")
        server.rounds += { server.loggedIn += alice; server.loggedIn += bob }
        server.rounds += { bob.takeSentText(); alice.hasEnded = true }
        server.rounds += { assertFalse("left" in bob.takeSentText(), "left at once"); now += grace }
        server.rounds += {}
        server.rounds += { assertTrue("left" in bob.takeSentText(), "still there after the grace") }
        run(grace)
    }

    @Test
    fun `a person who is back within the grace is not seen to leave`() {
        val alice = FakeSshClient("alice")
        val bob = FakeSshClient("bob", clientIp = "203.0.113.8")
        val aliceBack = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice; server.loggedIn += bob }
        server.rounds += { bob.takeSentText(); alice.hasEnded = true }
        server.rounds += { server.loggedIn += aliceBack }
        server.rounds += { bob.takeSentText(); now += grace }
        server.rounds += {}
        server.rounds += { assertFalse("left" in bob.takeSentText(), "seen to leave") }
        run(grace)
    }

    @Test
    fun `what was said while the connection was lost reaches the person when they are back`() {
        val alice = FakeSshClient("alice")
        val bob = FakeSshClient("bob", clientIp = "203.0.113.8")
        val aliceBack = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice; server.loggedIn += bob }
        server.rounds += { alice.hasEnded = true }
        server.rounds += { bob.clientSends("hello while you were away\r") }
        server.rounds += { server.loggedIn += aliceBack }
        server.rounds += { assertTrue("hello while you were away" in aliceBack.takeSentText(), "not delivered after the welcome") }
        run(grace)
    }
}
