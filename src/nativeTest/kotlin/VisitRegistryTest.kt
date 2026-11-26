package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.ssh.Buffer
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** How a visit begins and ends: let in or refused, then logged and closed when it's over. */
class VisitRegistryTest {
    private val logLines = mutableListOf<String>()
    private val proposed = mutableListOf<ChatCommand>()
    private val chat = Chat(onEvents = {})

    private fun registry(guard: FloodGuard, chat: Chat = Chat(onEvents = {})): VisitRegistry {
        val local = LocalCommandLog(chat)
        val recording = object : CommandLog {
            override fun propose(command: ChatCommand): CommandOutcome {
                proposed += command
                return local.propose(command)
            }
        }
        return VisitRegistry(chat, recording, guard, pickColor = { NickColor.CYAN })
    }

    private val visits = registry(FloodGuard(clock = { Duration.ZERO }), chat = chat)

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    // Every line logged since the test began.
    private fun logged(): List<String> = logLines.also { it += takeLogged() }

    private fun leaves() = logged().filter { " leave " in it }

    @Test
    fun `a client that logged in gets a visit`() {
        val visit = visits.openOrNull(FakeClientConnection("alice"))
        assertNotNull(visit)
        assertSame(visit, visits.visitOrNull(visit.user))
        assertEquals(listOf(visit), visits.all.toList())
    }

    @Test
    fun `a person who came in is logged with their nick and key and address`() {
        visits.openOrNull(FakeClientConnection("alice", clientAddress = "203.0.113.7:50001"))
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' join accepted"), logged())
    }

    @Test
    fun `a refused name is told why and closed with exit status 1 and logged`() {
        val hostile = FakeClientConnection("ali\u0007ce", clientAddress = "203.0.113.9:50001")
        assertNull(visits.openOrNull(hostile))
        assertTrue(NICK_NOT_ALLOWED_NOTICE in hostile.takeSentText())
        assertEquals(1, hostile.closeStatus)
        assertEquals(
            listOf("INFO 203.0.113.9:50001 SHA256:alice - join refused, username 'ali\\x07ce': nick not allowed"),
            logged(),
        )
    }

    @Test
    fun `a person's nick change is logged with their key`() {
        visits.openOrNull(FakeClientConnection("bob"))
        val client = FakeClientConnection("alice", clientAddress = "203.0.113.8:50002")
        val visit = visits.openOrNull(client)!!
        visit.receive(client.sends("/nick carol\n"))
        visit.showEvents()
        assertEquals(listOf("INFO 203.0.113.8:50002 SHA256:alice 'alice' nick changed to 'carol'"), logged().filter { " nick " in it })
    }

    @Test
    fun `a visit that broke a rule is closed and its leave is logged as a drop`() {
        val client = FakeClientConnection("alice", clientAddress = "203.0.113.5:40000")
        val visit = visits.openOrNull(client)!!
        visit.handleOverflow(Buffer.OUTPUT)
        visits.closeIfOver(visit)
        assertTrue(client.isClosed)
        assertNull(visits.visitOrNull(visit.user))
        assertNull(visits.visitOrNull(client))
        assertEquals("INFO 203.0.113.5:40000 SHA256:alice 'alice' leave dropped, not reading", leaves().single())
    }

    @Test
    fun `a lost connection is logged with libssh's explanation`() {
        val client = FakeClientConnection("alice", clientAddress = "203.0.113.7:50001")
        val visit = visits.openOrNull(client)!!
        visit.endConnection("Socket error: disconnected")
        visits.closeIfOver(visit)
        assertEquals("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave connection lost ('Socket error: disconnected')", leaves().single())
    }

    @Test
    fun `a lost connection that libssh did not explain is logged as such`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        visit.endConnection(error = null)
        visits.closeIfOver(visit)
        assertEquals("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave connection lost (no error)", leaves().single())
    }

    @Test
    fun `an explanation with a quote or a line end or a control character stays in its quotes`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        visit.endConnection("bad'\u001b[2J\nmore")
        visits.closeIfOver(visit)
        assertEquals("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave connection lost ('bad\\x27\\x1b[2J\\x0amore')", leaves().single())
    }

    @Test
    fun `a nick cannot end its quotes in the leave line`() {
        val visit = visits.openOrNull(FakeClientConnection("x': quit"))!!
        visits.shutDownAll()
        assertEquals("INFO 203.0.113.7:50001 ${visit.user.fingerprint} 'x\\x27: quit' leave server shutdown", leaves().single())
    }

    @Test
    fun `a quit and a drop are logged as what they are and not as lost`() {
        val quitting = FakeClientConnection("bob")
        val quitter = visits.openOrNull(quitting)!!
        quitter.receive(quitting.sends("/quit\r"))
        quitter.endConnection(error = null)
        visits.closeIfOver(quitter)
        val drop = visits.openOrNull(FakeClientConnection("carol"))!!
        drop.handleOverflow(Buffer.OUTPUT)
        visits.closeIfOver(drop)
        assertEquals(
            listOf("INFO 203.0.113.7:50001 SHA256:bob 'bob' leave quit", "INFO 203.0.113.7:50001 SHA256:carol 'carol' leave dropped, not reading"),
            leaves(),
        )
    }

    private fun leavesProposed() = proposed.filterIsInstance<ChatCommand.LeaveChat>()

    private fun lostVisit(name: String): Visit {
        val client = FakeClientConnection(name)
        val visit = visits.openOrNull(client)!!
        visit.endConnection(error = null)
        visits.closeIfOver(visit)
        return visit
    }

    @Test
    fun `a lost connection closes the visit and the person leaves the chat at once`() {
        val visit = lostVisit("alice")
        assertNull(visits.visitOrNull(visit.user))
        assertNull(chat.userOrNull("SHA256:alice"))
        assertEquals(listOf(ChatCommand.LeaveChat("SHA256:alice")), leavesProposed())
    }

    @Test
    fun `a quit leaves the chat before the client has closed the connection`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        visit.receive(client.sends("/quit\r"))
        visits.closeIfOver(visit)
        assertNull(chat.userOrNull("SHA256:alice"), "the person is still in the chat")
        assertEquals(false, client.isClosed, "the client has not closed the connection yet")
        assertEquals(listOf(visit), visits.all.toList())
    }

    @Test
    fun `the leave is proposed once however many times the visit is seen`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        visit.receive(client.sends("/quit\r"))
        repeat(3) { visits.closeIfOver(visit) } // while the client closes
        visit.endConnection(error = null)
        visits.closeIfOver(visit)
        assertEquals(listOf(ChatCommand.LeaveChat("SHA256:alice")), leavesProposed())
        assertTrue(visits.all.isEmpty())
    }

    @Test
    fun `a quit leaves the chat at once`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        visit.receive(client.sends("/quit\r"))
        visit.endConnection(error = null)
        visits.closeIfOver(visit)
        assertNull(chat.userOrNull("SHA256:alice"))
        assertEquals(1, leavesProposed().size, "a leave was proposed more than once")
    }

    @Test
    fun `a drop leaves the chat at once`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        visit.handleOverflow(Buffer.OUTPUT)
        visits.closeIfOver(visit)
        assertNull(chat.userOrNull("SHA256:alice"))
        assertEquals(1, leavesProposed().size, "a leave was proposed more than once")
    }

    @Test
    fun `a visit still going is left alone`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        visits.closeIfOver(visit)
        assertEquals(false, client.isClosed)
        assertEquals(emptyList(), leaves())
    }

    @Test
    fun `a shutdown tells everyone and closes every visit`() {
        val alice = FakeClientConnection("alice")
        visits.openOrNull(alice)
        visits.shutDownAll()
        assertTrue("server shutting down" in alice.takeSentText())
        assertTrue(alice.isClosed)
        assertTrue(visits.all.isEmpty())
    }

    @Test
    fun `a shutdown logs a leave for every visit`() {
        visits.openOrNull(FakeClientConnection("alice"))
        visits.openOrNull(FakeClientConnection("bob"))
        visits.shutDownAll()
        assertEquals(
            listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave server shutdown", "INFO 203.0.113.7:50001 SHA256:bob 'bob' leave server shutdown"),
            leaves(),
        )
    }

    @Test
    fun `a quit that still waits for its client at a shutdown is logged as a quit`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        visit.receive(client.sends("/quit\r"))
        visits.closeIfOver(visit)
        assertEquals(0, client.quitStatus, "the client was not told to quit")
        assertFalse(client.isClosed, "the visit was over before the shutdown")
        visits.shutDownAll()
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave quit"), leaves())
    }

    @Test
    fun `a nick change in the round the connection ends is logged before the leave`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        visit.receive(client.sends("/nick carol\r"))
        visit.endConnection(error = null)
        visits.closeIfOver(visit)
        assertTrue(client.isClosed, "the visit was not over")
        assertEquals(
            listOf(
                "INFO 203.0.113.7:50001 SHA256:alice 'alice' nick changed to 'carol'",
                "INFO 203.0.113.7:50001 SHA256:alice 'carol' leave connection lost (no error)",
            ),
            logged().drop(1),
        )
    }

    @Test
    fun `a different key is a different person`() {
        val alice = FakeClientConnection("alice")
        visits.openOrNull(alice)
        visits.openOrNull(FakeClientConnection("bob"))
        assertEquals(false, alice.isClosed)
        assertEquals(2, visits.all.size)
    }

    // A login, its end and a new login with the same key, under a guard that lets one message through: does the second one get through?
    private fun newLoginIsRefused(): Boolean {
        val guard = FloodGuard(clock = { Duration.ZERO }, burst = 1)
        val visits = registry(guard)
        val first = FakeClientConnection("alice")
        val second = FakeClientConnection("alice")
        val firstVisit = visits.openOrNull(first)!!.also { it.receive(first.sends("one\r")) }
        firstVisit.endConnection(error = null)
        visits.closeIfOver(firstVisit)
        visits.openOrNull(second)!!.also { it.receive(second.sends("two\r")) }
        return TOO_MANY_MESSAGES_NOTICE in second.takeSentText()
    }

    @Test
    fun `the allowance is counted per key so a new login does not start afresh`() {
        assertEquals(true, newLoginIsRefused())
    }

    @Test
    fun `a join is proposed with the picked color`() {
        val first = visits.openOrNull(FakeClientConnection("alice"))!!
        val joins = proposed.filterIsInstance<ChatCommand.Join>()
        assertEquals(listOf(NickColor.CYAN), joins.map { it.color })
        assertEquals(NickColor.CYAN, first.user.profile.color)
    }

    @Test
    fun `a nick that is taken is told with that nick and closed with exit status 1 and logged`() {
        visits.openOrNull(FakeClientConnection("alice"))
        val second = FakeClientConnection("ALICE", clientAddress = "203.0.113.7:50001")
        assertNull(visits.openOrNull(second))
        assertTrue("* name 'ALICE' is taken, please connect with another one" in second.takeSentText())
        assertEquals(1, second.closeStatus)
        assertEquals("INFO 203.0.113.7:50001 SHA256:ALICE - join refused, username 'ALICE': nick taken", logged().last())
    }

    @Test
    fun `a key that is in the chat already is told and closed with exit status 1 and logged and the old visit is left alone`() {
        val old = FakeClientConnection("alice")
        val oldVisit = visits.openOrNull(old)!!
        val again = FakeClientConnection("alice", clientAddress = "203.0.113.7:50001")
        assertNull(visits.openOrNull(again))
        assertTrue(ALREADY_LOGGED_IN_NOTICE in again.takeSentText())
        assertEquals(1, again.closeStatus)
        assertEquals("INFO 203.0.113.7:50001 SHA256:alice - join refused, username 'alice': already in", logged().last())
        assertEquals(false, old.isClosed)
        assertEquals(listOf(oldVisit), visits.all.toList())
    }

    @Test
    fun `a refused client gets no visit and does not come into the chat`() {
        val bob = visits.openOrNull(FakeClientConnection("bob"))!!
        bob.user.takeEvents()
        visits.openOrNull(FakeClientConnection("ali\u0007ce"))
        assertEquals(listOf(bob), visits.all.toList())
        assertTrue(bob.user.takeEvents().isEmpty())
    }

    @Test
    fun `a visit is found by its client until it is closed`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        assertEquals(visit, visits.visitOrNull(client))
        visit.endConnection(error = null)
        visits.closeIfOver(visit)
        assertNull(visits.visitOrNull(client))
    }

    @Test
    fun `a refused client has no visit`() {
        visits.openOrNull(FakeClientConnection("bob"))
        val hostile = FakeClientConnection("ali\u0007ce")
        visits.openOrNull(hostile)
        assertNull(visits.visitOrNull(hostile))
    }

    @Test
    fun `a person whose first visit is over can come in again with the same key`() {
        val first = visits.openOrNull(FakeClientConnection("alice"))!!
        first.endConnection(error = null)
        visits.closeIfOver(first)
        val second = visits.openOrNull(FakeClientConnection("alice"))
        assertNotNull(second)
        assertEquals(listOf(second), visits.all.toList())
    }

}
