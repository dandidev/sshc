package io.github.dandidev.sshc

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.house.Clubhouse
import io.github.dandidev.sshc.house.GIVEN_UP_AFTER
import io.github.dandidev.sshc.house.WAITING_TOLD_AFTER
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ConnectionEvent
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// A time that a periodic check would have taken; the reactor has none, so only an event may end a visit.
private val TIME_FOR_A_CHECK = 500.milliseconds

/** The event loop round by round, against a fake server: no libssh, no sockets, no timing. */
class EventLoopTest {
    private val server = FakeSshServer()
    private val logLines = mutableListOf<String>()
    private var now = Duration.ZERO
    private var club: Club = Club()
    private var cluster: ClubBase = Alone()

    private fun run(): StopRequest {
        val eventLoop = EventLoop(
            server,
            Clubhouse(server, club, FloodGuard(clock = { now }), clock = { now }, node = NODE, run = RUN),
            cluster,
            tryConsumeShutdownRequest = server::tryConsumeShutdownRequest,
        )
        return eventLoop.run()
    }

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    // Every line logged since the test began.
    private fun logged(): List<String> = logLines.also { it += takeLogged() }

    @Test
    fun `the loop waits only until someone who waits to join is due`() {
        val delayed = DelayedClub()
        club = delayed
        val alice = server.client("alice")
        server.rounds += { server.events += alice.connected }
        server.rounds += { now = GIVEN_UP_AFTER }
        run()
        assertEquals(listOf(Duration.INFINITE, WAITING_TOLD_AFTER), server.timeouts.take(2))
        assertTrue(alice.isClosed, "the join was not given up")
    }

    @Test
    fun `a client whose login is done joins the club in that round`() {
        val alice = server.client("alice")
        server.rounds += { server.events += alice.connected }
        server.rounds += { assertTrue("Welcome" in alice.takeSentText(), "welcomed in the first round") }
        run()
    }

    @Test
    fun `a client with a name the club refuses is told why and dropped`() {
        val hostile = server.client("ali\u0007ce", clientAddress = "203.0.113.9:50001")
        val alice = server.client("alice")
        val bob = server.client("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { listOf(alice, hostile, bob).forEach { server.events += it.connected } }
        server.rounds += { bob.takeSentText(); server.events += hostile.sends("hello\r") }
        server.rounds += { assertFalse("hello" in bob.takeSentText(), "never a visit") }
        run()
        // The notice is wider than the terminal, so it is wrapped where it had a space.
        assertTrue(hostile.takeSentText().replace("\r\n", " ").contains(NICK_NOT_ALLOWED_NOTICE))
        assertEquals(1, hostile.closeStatus)
        assertTrue(hostile.isClosed)
        val refusal = "INFO 203.0.113.9:50001 SHA256:alice - join refused, username 'ali\\x07ce': nick not allowed"
        assertTrue(refusal in logged(), "$logLines")
    }

    @Test
    fun `what a client sends is served in the round it arrives`() {
        val alice = server.client("alice")
        val bob = server.client("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { server.events += alice.connected; server.events += bob.connected }
        server.rounds += { bob.takeSentText(); server.events += alice.sends("hello\r") }
        server.rounds += { assertTrue("hello" in bob.takeSentText(), "bob sees it in the same round") }
        run()
    }

    @Test
    fun `a client whose output overflowed is closed in that round`() {
        val alice = server.client("alice")
        val bob = server.client("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { server.events += alice.connected; server.events += bob.connected }
        server.rounds += { server.events += ConnectionEvent.Overflowed(bob.id, Buffer.OUTPUT); server.events += alice.sends("hello\r") }
        server.rounds += { assertTrue(bob.isClosed, "bob stays open until something else happens to him") }
        run()
        assertTrue("INFO 203.0.113.8:50001 SHA256:bob 'bob' leave dropped, not reading" in logged(), "$logLines")
    }

    @Test
    fun `a shutdown tells the chatting users and closes every connection`() {
        val alice = server.client("alice")
        server.rounds += { server.events += alice.connected }
        server.rounds += { alice.takeSentText() }
        run()
        assertTrue(alice.takeSentText().contains("server shutting down"))
        assertTrue(alice.isClosed)
    }

    @Test
    fun `a client that logged in as the shutdown came is told of it and closed`() {
        val alice = server.client("alice")
        server.events += alice.connected
        run()
        assertTrue(alice.takeSentText().contains("server shutting down"))
        assertTrue(alice.isClosed)
    }

    @Test
    fun `a connection lost as the shutdown came is logged as lost`() {
        val alice = server.client("alice")
        server.events += alice.connected
        server.events += alice.ends("gone")
        run()
        val leave = logged().single { "'alice' leave" in it }
        assertTrue("lost" in leave && "gone" in leave, leave)
    }

    @Test
    fun `a shutdown logs that the reactor stopped after the leaves`() {
        server.rounds += { server.events += server.client("alice").connected }
        run()
        assertEquals("INFO - - - stop reactor stopped", logged().last())
    }

    @Test
    fun `with nothing to do the reactor waits without a limit`() {
        server.rounds += {}
        run()
        assertEquals(Duration.INFINITE, server.timeouts.first())
    }

    @Test
    fun `the reactor ends no visit without an event`() {
        val alice = server.client("alice")
        val bob = server.client("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { server.events += alice.connected; server.events += bob.connected }
        server.rounds += { bob.takeSentText(); now += TIME_FOR_A_CHECK }
        server.rounds += {}
        server.rounds += { assertFalse("left" in bob.takeSentText(), "found alice with no check or signal") }
        run()
    }

    @Test
    fun `a person who quit is closed in that round and what comes after is ignored`() {
        val alice = server.client("alice")
        val bob = server.client("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { server.events += alice.connected; server.events += bob.connected }
        server.rounds += { bob.takeSentText(); server.events += alice.sends("/quit\r"); server.events += alice.sends("late\r") }
        server.rounds += { assertTrue(alice.isClosed, "alice is still open"); assertEquals(0, alice.closeStatus) }
        run()
        val seen = bob.takeSentText()
        assertTrue("left" in seen, seen)
        assertFalse("late" in seen, seen)
    }

    @Test
    fun `a person whose connection was lost leaves at once`() {
        val alice = server.client("alice")
        val bob = server.client("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { server.events += alice.connected; server.events += bob.connected }
        server.rounds += { bob.takeSentText(); server.events += alice.ends() }
        server.rounds += { assertTrue("left" in bob.takeSentText(), "still there after the connection was lost") }
        run()
    }

    @Test
    fun `what the cluster does in a round is handed out in that round`() {
        val fake = FakeCluster()
        cluster = fake
        club = fake.club
        val alice = server.client("alice")
        fake.onAdvance = { if (it == 2) fake.club.apply(ClubCommand.Join(presence("bob"), fingerprint("bob"), nick("bob"), NickColor.RED)) }
        server.rounds += { server.events += alice.connected }
        server.rounds += { alice.takeSentText() }
        server.rounds += { assertTrue("bob" in alice.takeSentText(), "alice was told in the round the cluster applied it") }
        run()
    }

    @Test
    fun `the reactor waits no longer than the cluster says`() {
        val fake = FakeCluster().also { it.dueIn = 70.milliseconds }
        cluster = fake
        server.rounds += {}
        run()
        assertEquals(70.milliseconds, server.timeouts.first())
    }

    @Test
    fun `the reactor waits only until the house is due when that is sooner than the cluster`() {
        val delayed = DelayedClub()
        club = delayed
        cluster = FakeCluster().also { it.dueIn = 10.seconds }
        val alice = server.client("alice")
        server.rounds += { server.events += alice.connected }
        run()
        assertEquals(WAITING_TOLD_AFTER, server.timeouts[1])
    }

    @Test
    fun `a node cut off tells its users the club is lost and closes them and ends the loop as lost`() {
        val fake = FakeCluster()
        cluster = fake
        club = fake.club
        val alice = server.client("alice")
        server.rounds += { server.events += alice.connected }
        server.rounds += { alice.takeSentText(); fake.stopRequest = StopRequest.Lost(4) }
        server.rounds += { error("the loop went on after the node was cut off") }
        assertEquals(StopRequest.Lost(4), run())
        assertTrue("lost contact with the club" in alice.takeSentText())
        assertTrue(alice.isClosed)
        assertEquals("close", fake.calls.last())
    }

    @Test
    fun `a stop that what arrived in the round takes back is not carried out`() {
        val fake = FakeCluster()
        cluster = fake
        // The club looks lost until it reads what arrived, which comes in the round's advance.
        fake.stopRequest = StopRequest.Lost(4)
        fake.onAdvance = { fake.stopRequest = null }
        val alice = server.client("alice")
        server.rounds += { server.events += alice.connected }
        server.rounds += { assertFalse(alice.isClosed, "the node stopped before it read what arrived") }
        assertEquals(StopRequest.Shutdown, run())
    }

    @Test
    fun `a shutdown ends the loop as a shutdown`() {
        server.rounds += {}
        assertEquals(StopRequest.Shutdown, run())
    }

    @Test
    fun `a shutdown has the cluster advance once more and then closes it last`() {
        val fake = FakeCluster()
        cluster = fake
        server.rounds += {}
        run()
        assertEquals(listOf("advance", "advance", "close"), fake.calls)
        assertEquals("close", fake.calls.last())
    }
}
