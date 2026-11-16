package io.github.dandidev.sshc

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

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
        assertEquals(listOf(HOUSEKEEPING_INTERVAL_MS.toInt(), 0, HOUSEKEEPING_INTERVAL_MS.toInt()), server.timeouts.take(3))
    }

    // The housekeeping that notices a lost connection runs when this much time has passed.
    private fun housekeepingIsDue() {
        now += HOUSEKEEPING_INTERVAL_MS.milliseconds
    }

    @Test
    fun `a person whose connection was lost leaves when the grace is over`() {
        val alice = FakeSshClient("alice")
        val bob = FakeSshClient("bob", clientIp = "203.0.113.8")
        server.rounds += { server.loggedIn += alice; server.loggedIn += bob }
        server.rounds += { bob.takeSentText(); alice.hasEnded = true; housekeepingIsDue() }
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
        server.rounds += { bob.takeSentText(); alice.hasEnded = true; housekeepingIsDue() }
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
        server.rounds += { alice.hasEnded = true; housekeepingIsDue() }
        server.rounds += { bob.clientSends("hello while you were away\r") }
        server.rounds += { server.loggedIn += aliceBack }
        server.rounds += { assertTrue("hello while you were away" in aliceBack.takeSentText(), "not delivered after the welcome") }
        run(grace)
    }
}
