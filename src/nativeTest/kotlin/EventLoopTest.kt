package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.ClientOverflow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// What the reactor passes to wait without a limit.
private const val NO_LIMIT = -1

private const val SLACK_MS = 100

/** The event loop round by round, against a fake server: no libssh, no sockets, no timing. */
class EventLoopTest {
    private val server = FakeSshServer()
    private val logLines = mutableListOf<String>()
    private val logQueue = LogQueue(output = { logLines += it })
    private var now = Duration.ZERO
    private val grace = 30.seconds
    private val slack = SLACK_MS.milliseconds
    private val timing = ScheduledTiming(WakeSchedule(slack))
    private val polling = PollingTiming(start = Duration.ZERO)

    private fun run(lostGrace: Duration = Duration.ZERO, timing: LoopTiming = this.timing) {
        val eventLoop = EventLoop(
            server, logQueue,
            clock = { now },
            lostGrace = lostGrace,
            timing = timing,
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
    fun `with nothing scheduled the reactor waits without a limit`() {
        server.rounds += {}
        run()
        assertEquals(NO_LIMIT, server.timeouts.first())
    }

    @Test
    fun `the reactor waits until the time asked for plus the slack`() {
        timing.wakeAt(now + 2.seconds)
        server.rounds += {}
        run()
        assertEquals(2000 + SLACK_MS, server.timeouts.first())
    }

    @Test
    fun `a wake that is overdue is not waited for`() {
        now = 10.seconds
        timing.wakeAt(5.seconds)
        server.rounds += {}
        run()
        assertEquals(0, server.timeouts.first())
    }

    @Test
    fun `times asked for close together are one wake`() {
        repeat(10) { timing.wakeAt(now + 2.seconds + (3 * it).milliseconds) }
        server.rounds += { now += 2.seconds + slack }
        server.rounds += {}
        run()
        assertEquals(listOf(2000 + SLACK_MS, NO_LIMIT), server.timeouts.take(2))
    }

    @Test
    fun `the reactor waits until the first lost connection's grace is over plus the slack`() {
        val alice = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice }
        server.rounds += { alice.hasEnded = true }
        server.rounds += {}
        run(grace)
        assertEquals(grace.inWholeMilliseconds.toInt() + SLACK_MS, server.timeouts[2])
    }

    @Test
    fun `the reactor waits only until the earlier of the wakes asked for`() {
        val alice = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice }
        server.rounds += { alice.hasEnded = true; timing.wakeAt(now + 2.seconds) }
        server.rounds += {}
        run(grace)
        assertEquals(2000 + SLACK_MS, server.timeouts[2])
    }

    @Test
    fun `the polling reactor waits for the rest of the check interval`() {
        server.rounds += {}
        run(timing = polling)
        assertEquals(CHECK_INTERVAL.inWholeMilliseconds.toInt(), server.timeouts.first())
    }

    @Test
    fun `the polling reactor doesn't wait while the server has more login work`() {
        server.rounds += { server.hasMoreLoginWork = true }
        server.rounds += { server.hasMoreLoginWork = false }
        server.rounds += {}
        run(timing = polling)
        val interval = CHECK_INTERVAL.inWholeMilliseconds.toInt()
        assertEquals(listOf(interval, 0, interval), server.timeouts.take(3))
    }

    @Test
    fun `the polling reactor finds a connection that ended without a sign at the next check`() {
        val alice = FakeSshClient("alice")
        val bob = FakeSshClient("bob", clientIp = "203.0.113.8")
        server.rounds += { server.loggedIn += alice; server.loggedIn += bob }
        server.rounds += { bob.takeSentText(); alice.endWithoutSignal(); now += CHECK_INTERVAL }
        server.rounds += {}
        server.rounds += { assertTrue("left" in bob.takeSentText(), "the check didn't find alice") }
        run(timing = polling)
    }

    @Test
    fun `the scheduled reactor does not look for a connection that ended without a sign`() {
        val alice = FakeSshClient("alice")
        val bob = FakeSshClient("bob", clientIp = "203.0.113.8")
        server.rounds += { server.loggedIn += alice; server.loggedIn += bob }
        server.rounds += { bob.takeSentText(); alice.endWithoutSignal(); now += CHECK_INTERVAL }
        server.rounds += {}
        server.rounds += { assertFalse("left" in bob.takeSentText(), "found alice with no check or signal") }
        run()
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
