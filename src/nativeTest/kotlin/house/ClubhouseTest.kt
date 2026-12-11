package io.github.dandidev.sshc.house

import kotlin.test.assertFalse
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.NODE
import io.github.dandidev.sshc.RUN
import io.github.dandidev.sshc.FakeClient
import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.RecordingClub
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.TOO_MANY_MESSAGES_NOTICE
import io.github.dandidev.sshc.ALREADY_LOGGED_IN_NOTICE
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** The house as a whole: who comes in past the door and the reception, what reaches which visit, and what is left once one ends. */
class ClubhouseTest {
    private val logLines = mutableListOf<String>()
    private val club = RecordingClub()
    private val ssh = FakeSshServer()

    private val visits = Clubhouse(ssh, club, FloodGuard(clock = { Duration.ZERO }), clock = { Duration.ZERO }, node = NODE, run = RUN, pickColor = { NickColor.CYAN })

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    // Every line logged since the test began.
    private fun logged(): List<String> = logLines.also { it += takeLogged() }

    private fun leaves() = logged().filter { " leave " in it }

    private fun said() = club.applied.filterIsInstance<ClubCommand.Say>().map { it.text }

    private fun leavesApplied() = club.applied.filterIsInstance<ClubCommand.LeaveClub>()

    private fun connect(name: String): FakeClient = ssh.client(name).also { visits.handle(it.connected) }

    @Test
    fun `the first connections of two nodes are two people in one club`() {
        val shared = RecordingClub()
        val (here, there) = listOf(1L, 2L).map { node ->
            FakeSshServer().let { server ->
                val house = Clubhouse(server, shared, FloodGuard(clock = { Duration.ZERO }), clock = { Duration.ZERO }, node = NodeId(node), run = RUN)
                server.client(if (node == 1L) "alice" else "bob").also { house.handle(it.connected) }
            }
        }
        assertEquals(here.id, there.id)
        assertTrue("Welcome, " in there.takeSentText())
        assertFalse(there.isClosed)
    }

    @Test
    fun `what a client that logged in sends reaches the club under its own presence`() {
        val alice = connect("alice")
        visits.handle(alice.sends("hello\r"))
        assertEquals(listOf("hello"), said())
        assertEquals(listOf(alice.id.presence(NODE, RUN)), club.applied.filterIsInstance<ClubCommand.Say>().map { it.presence })
        assertEquals(false, alice.isClosed)
        assertEquals(emptyList(), leaves())
    }

    @Test
    fun `at the shutdown a line is not served but a newcomer and an end are`() {
        val alice = connect("alice")
        val bob = ssh.client("bob")
        visits.handleAtShutdown(alice.sends("hello\r"))
        visits.handleAtShutdown(bob.connected)
        visits.handleAtShutdown(alice.ends("gone"))
        assertEquals(emptyList(), said())
        assertTrue(ClubCommand.Join::class in club.applied.map { it::class }.drop(1), "bob not let in")
        assertEquals(listOf(alice.id.presence(NODE, RUN)), leavesApplied().map { it.presence })
    }

    @Test
    fun `each person is shown their own events`() {
        val alice = connect("alice")
        val bob = connect("bob")
        visits.deliver()
        assertTrue("Welcome, " in alice.takeSentText())
        bob.takeSentText()
        visits.handle(alice.sends("hello\r"))
        alice.takeSentText()
        visits.deliver()
        assertTrue("hello" in bob.takeSentText())
        assertEquals("", alice.takeSentText())
    }

    @Test
    fun `a refused client's input never reaches the club`() {
        connect("bob")
        val hostile = connect("ali\u0007ce")
        visits.handle(hostile.sends("hello\r"))
        assertEquals(emptyList(), said())
    }

    @Test
    fun `a lost connection closes the visit and the person leaves the club at once`() {
        val alice = connect("alice")
        visits.handle(alice.ends())
        assertTrue(alice.isClosed)
        assertEquals(listOf(ClubCommand.LeaveClub(alice.id.presence(NODE, RUN))), leavesApplied())
    }

    @Test
    fun `a quit leaves the club and closes the client at once`() {
        val alice = connect("alice")
        visits.handle(alice.sends("/quit\r"))
        assertTrue(alice.isClosed)
        assertEquals(0, alice.closeStatus)
        assertEquals(1, leavesApplied().size, "the club was given a leave more than once")
    }

    @Test
    fun `a drop leaves the club at once and is logged`() {
        val alice = connect("alice")
        visits.handle(alice.overflows(Buffer.OUTPUT))
        assertTrue(alice.isClosed)
        assertEquals(1, leavesApplied().size, "the club was given a leave more than once")
        assertEquals("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave dropped, not reading", leaves().single())
    }

    @Test
    fun `what comes from a client whose visit is over is ignored`() {
        val alice = connect("alice")
        visits.handle(alice.ends())
        visits.handle(alice.sends("late\r"))
        visits.handle(alice.ends())
        assertEquals(emptyList(), said())
        assertEquals(1, leaves().size, "$logLines")
    }

    @Test
    fun `a shutdown tells everyone and closes every visit`() {
        val alice = connect("alice")
        val bob = connect("bob")
        visits.close()
        for (client in listOf(alice, bob)) {
            assertTrue("server shutting down" in client.takeSentText())
            assertTrue(client.isClosed)
        }
    }

    @Test
    fun `a shutdown logs a leave for every visit and has each person leave the club`() {
        connect("alice")
        connect("bob")
        visits.close()
        assertEquals(
            listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave server shutdown", "INFO 203.0.113.7:50001 SHA256:bob 'bob' leave server shutdown"),
            leaves(),
        )
        assertEquals(2, leavesApplied().size)
    }

    @Test
    fun `a shutdown leaves no visit behind`() {
        connect("alice")
        visits.close()
        visits.close()
        assertEquals(1, leaves().size, "$logLines")
    }

    @Test
    fun `a nick change in the round the connection ends is logged before the leave`() {
        val alice = connect("alice")
        visits.handle(alice.sends("/nick carol\r"))
        visits.handle(alice.ends())
        assertTrue(alice.isClosed, "the visit was not over")
        assertEquals(
            listOf(
                "INFO 203.0.113.7:50001 SHA256:alice 'alice' nick changed to 'carol'",
                "INFO 203.0.113.7:50001 SHA256:alice 'carol' leave connection lost (no error)",
            ),
            logged().drop(1),
        )
    }

    // A login, its end and a new login with the same key, under a guard that lets one message through: does the second one get through?
    @Test
    fun `the allowance is counted per key so a new login does not start afresh`() {
        val visits = Clubhouse(ssh, club, FloodGuard(clock = { Duration.ZERO }, burst = 1), clock = { Duration.ZERO }, node = NODE, run = RUN)
        val first = ssh.client("alice")
        visits.handle(first.connected)
        visits.handle(first.sends("one\r"))
        visits.handle(first.ends())
        val second = ssh.client("alice")
        visits.handle(second.connected)
        visits.handle(second.sends("two\r"))
        assertTrue(TOO_MANY_MESSAGES_NOTICE in second.takeSentText())
    }

    @Test
    fun `a person whose first visit is over can come in again with the same key`() {
        val first = connect("alice")
        visits.handle(first.ends())
        val second = connect("alice")
        assertEquals(false, second.isClosed)
        visits.handle(second.sends("again\r"))
        assertEquals(listOf("again"), said())
    }

    @Test
    fun `a second login of a key leaves the first visit as it was`() {
        val first = connect("alice")
        val again = connect("alice")
        assertTrue(again.isClosed)
        visits.deliver()
        assertTrue("Welcome, " in first.takeSentText())
        visits.handle(first.sends("still\r"))
        assertEquals(listOf("still"), said())
        visits.handle(first.ends())
    }

    @Test
    fun `a guest is checked in under their presence and welcomed and logged`() {
        val alice = ssh.client("alice", clientAddress = "203.0.113.7:50001")
        visits.handle(alice.connected)
        assertEquals(listOf(alice.id.presence(NODE, RUN)), club.applied.filterIsInstance<ClubCommand.Join>().map { it.presence })
        assertTrue("Welcome, " in alice.takeSentText())
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' join accepted"), logged())
    }

    @Test
    fun `a join is given to the club with the picked color`() {
        connect("alice")
        assertEquals(listOf(NickColor.CYAN), club.applied.filterIsInstance<ClubCommand.Join>().map { it.color })
    }

    @Test
    fun `a nick that is taken is told with that nick and closed with exit status 1`() {
        connect("alice")
        val second = connect("ALICE")
        assertTrue("* name 'ALICE' is taken, please connect with another one" in second.takeSentText())
        assertEquals(1, second.closeStatus)
    }

    @Test
    fun `a key that is in the club already is told and closed and the old client is left alone`() {
        val old = connect("alice")
        val again = connect("alice")
        assertTrue(ALREADY_LOGGED_IN_NOTICE in again.takeSentText())
        assertEquals(1, again.closeStatus)
        assertEquals(false, old.isClosed)
    }

    @Test
    fun `a name that is no nick never reaches the club`() {
        connect("ali\u0007ce")
        assertTrue(club.applied.isEmpty())
    }
}
