package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.ssh.Buffer
import kotlinx.coroutines.runBlocking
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
    private val log = Log(output = { logLines += it })
    private val proposed = mutableListOf<ChatCommand>()
    private val chat = Chat(onEvents = {})

    private fun registry(
        guard: FloodGuard,
        log: Log,
        chat: Chat = Chat(onEvents = {}),
    ): VisitRegistry {
        val local = LocalCommandLog(chat)
        val recording = object : CommandLog {
            override fun propose(command: ChatCommand): Admission? {
                proposed += command
                return local.propose(command)
            }
        }
        return VisitRegistry(chat, recording, guard, log, pickColor = { NickColor.CYAN })
    }

    private val visits = registry(FloodGuard(clock = { Duration.ZERO }), log, chat = chat)

    private fun logged(): List<String> {
        log.close()
        runBlocking { log.drain() }
        return logLines
    }

    private fun leaves() = logged().filter { "\tLEAVE\t" in it }

    @Test
    fun `a client that logged in gets a visit`() {
        val visit = visits.openOrNull(FakeClientConnection("alice"))
        assertNotNull(visit)
        assertSame(visit, visits.visitOrNull(visit.user))
        assertEquals(listOf(visit), visits.all.toList())
    }

    @Test
    fun `a person who came in is logged with the name they asked for and the nick they got`() {
        visits.openOrNull(FakeClientConnection("alice", clientAddress = "203.0.113.7:50001"))
        assertTrue(logged().single().endsWith("\tCONNECT\t1\t203.0.113.7:50001\tSHA256:alice\talice\talice\tADMITTED\t"))
    }

    @Test
    fun `a refused name is told why and closed with exit status 1 and logged`() {
        val hostile = FakeClientConnection("ali\u0007ce", clientAddress = "203.0.113.9:50001")
        assertNull(visits.openOrNull(hostile))
        assertTrue(NICK_NOT_ALLOWED_NOTICE in hostile.takeSentText())
        assertEquals(1, hostile.closeStatus)
        assertTrue(logged().single().endsWith("\tCONNECT\t1\t203.0.113.9:50001\tSHA256:alice\tali\\x07ce\t\tNICK_NOT_ALLOWED\t"), logged().toString())
    }

    @Test
    fun `a person's nick change is logged under the number of their connection`() {
        visits.openOrNull(FakeClientConnection("bob"))
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        client.clientSends("/nick carol\n")
        visit.processReceived()
        visit.showEvents()
        assertEquals(listOf("\tNICK_CHANGE\t2\t\t\t\tcarol\tCHANGED\talice"), logged().filter { "\tNICK_CHANGE\t" in it }.map { it.substringAfter("Z") })
    }

    @Test
    fun `a visit that broke a rule is closed and its leave is logged as a drop`() {
        val client = FakeClientConnection("alice", clientAddress = "203.0.113.7:50001")
        val visit = visits.openOrNull(client)!!
        client.overflowedBuffer = Buffer.OUTPUT
        visit.flush()
        visits.closeIfOver(visit)
        assertTrue(client.isClosed)
        assertNull(visits.visitOrNull(visit.user))
        assertTrue(leaves().single().endsWith("\tLEAVE\t1\t\t\t\t\tDROPPED\tNOT_READING"))
    }

    @Test
    fun `a lost connection is logged with libssh's explanation`() {
        val client = FakeClientConnection("alice", clientAddress = "203.0.113.7:50001")
        val visit = visits.openOrNull(client)!!
        client.disconnectReason = "Socket error: disconnected"
        client.isDisconnected = true
        visits.closeIfOver(visit)
        assertTrue(leaves().single().endsWith("\tLEAVE\t1\t\t\t\t\tLOST\tSocket error: disconnected"))
    }

    @Test
    fun `a lost connection that libssh did not explain is logged as such`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        client.isDisconnected = true
        visits.closeIfOver(visit)
        assertTrue(leaves().single().endsWith("\tLEAVE\t1\t\t\t\t\tLOST\tno error"))
    }

    @Test
    fun `an explanation with a separator or a control character stays in its field`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        client.disconnectReason = "bad;text\nmore"
        client.isDisconnected = true
        visits.closeIfOver(visit)
        val line = leaves().single()
        assertEquals(9, line.split("\t").size, line)
        assertFalse('\n' in line, line)
    }

    @Test
    fun `a quit and a drop are logged as what they are and not as lost`() {
        val quitting = FakeClientConnection("bob")
        val quitter = visits.openOrNull(quitting)!!
        quitting.clientSends("/quit\r")
        quitter.processReceived()
        quitter.flush()
        quitting.isDisconnected = true
        visits.closeIfOver(quitter)
        val dropped = FakeClientConnection("carol")
        val drop = visits.openOrNull(dropped)!!
        dropped.overflowedBuffer = Buffer.OUTPUT
        drop.flush()
        visits.closeIfOver(drop)
        assertTrue(logged().none { "\tLOST\t" in it }, logged().toString())
        assertTrue(leaves().any { it.endsWith("\tLEAVE\t1\t\t\t\t\tQUIT\t") }, leaves().toString())
        assertTrue(leaves().any { it.endsWith("\tLEAVE\t2\t\t\t\t\tDROPPED\tNOT_READING") }, leaves().toString())
    }

    private fun leavesProposed() = proposed.filterIsInstance<ChatCommand.LeaveChat>()

    private fun lostVisit(name: String): Visit {
        val client = FakeClientConnection(name)
        val visit = visits.openOrNull(client)!!
        client.isDisconnected = true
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
        client.clientSends("/quit\r")
        visit.processReceived()
        visit.flush()
        visits.closeIfOver(visit)
        assertNull(chat.userOrNull("SHA256:alice"), "the person is still in the chat")
        assertEquals(false, client.isClosed, "the client has not closed the connection yet")
        assertEquals(listOf(visit), visits.all.toList())
    }

    @Test
    fun `the leave is proposed once however many times the visit is seen`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        client.clientSends("/quit\r")
        visit.processReceived()
        visit.flush()
        repeat(3) { visits.closeIfOver(visit) } // while the client closes
        client.isDisconnected = true
        visits.closeIfOver(visit)
        assertEquals(listOf(ChatCommand.LeaveChat("SHA256:alice")), leavesProposed())
        assertTrue(visits.all.isEmpty())
    }

    @Test
    fun `a quit leaves the chat at once`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        client.clientSends("/quit\r")
        visit.processReceived()
        visit.flush()
        client.isDisconnected = true
        visits.closeIfOver(visit)
        assertNull(chat.userOrNull("SHA256:alice"))
        assertEquals(1, leavesProposed().size, "a leave was proposed more than once")
    }

    @Test
    fun `a drop leaves the chat at once`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        client.overflowedBuffer = Buffer.OUTPUT
        visit.flush()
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
            listOf("\tLEAVE\t1\t\t\t\t\tSHUTDOWN\t", "\tLEAVE\t2\t\t\t\t\tSHUTDOWN\t"),
            leaves().map { it.substringAfter("Z") },
        )
    }

    @Test
    fun `a quit that still waits for its client at a shutdown is logged as a quit`() {
        val client = FakeClientConnection("alice")
        val visit = visits.openOrNull(client)!!
        client.clientSends("/quit\r")
        visit.processReceived()
        visit.flush()
        visits.closeIfOver(visit)
        assertEquals(0, client.quitStatus, "the client was not told to quit")
        assertFalse(client.isClosed, "the visit was over before the shutdown")
        visits.shutDownAll()
        assertEquals(listOf("\tLEAVE\t1\t\t\t\t\tQUIT\t"), leaves().map { it.substringAfter("Z") })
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
        val visits = registry(guard, log)
        val first = FakeClientConnection("alice")
        val second = FakeClientConnection("alice")
        val firstVisit = visits.openOrNull(first)!!.also { first.clientSends("one\r"); it.processReceived() }
        first.isDisconnected = true
        visits.closeIfOver(firstVisit)
        visits.openOrNull(second)!!.also { second.clientSends("two\r"); it.processReceived() }
        second.flush()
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
        assertTrue(logged().last().endsWith("\tCONNECT\t2\t203.0.113.7:50001\tSHA256:ALICE\tALICE\tALICE\tNICK_TAKEN\t"), logged().toString())
    }

    @Test
    fun `a key that is in the chat already is told and closed with exit status 1 and logged and the old visit is left alone`() {
        val old = FakeClientConnection("alice")
        val oldVisit = visits.openOrNull(old)!!
        val again = FakeClientConnection("alice", clientAddress = "203.0.113.7:50001")
        assertNull(visits.openOrNull(again))
        assertTrue(ALREADY_LOGGED_IN_NOTICE in again.takeSentText())
        assertEquals(1, again.closeStatus)
        assertTrue(logged().last().endsWith("\tCONNECT\t2\t203.0.113.7:50001\tSHA256:alice\talice\t\tALREADY_IN\t"), logged().toString())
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
    fun `a person whose first visit is over can come in again with the same key`() {
        val firstClient = FakeClientConnection("alice")
        val first = visits.openOrNull(firstClient)!!
        firstClient.isDisconnected = true
        visits.closeIfOver(first)
        val second = visits.openOrNull(FakeClientConnection("alice"))
        assertNotNull(second)
        assertEquals(listOf(second), visits.all.toList())
    }

}
