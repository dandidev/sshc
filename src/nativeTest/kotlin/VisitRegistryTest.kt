package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.ssh.ClientOverflow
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
    private val logQueue = LogQueue(output = { logLines += it })
    private val proposed = mutableListOf<ChatCommand>()
    private val chat = Chat(onEvents = {})

    private fun registry(
        guard: FloodGuard,
        logQueue: LogQueue,
        chat: Chat = Chat(onEvents = {}),
    ): VisitRegistry {
        val local = LocalCommandLog(chat)
        val recording = object : CommandLog {
            override fun propose(command: ChatCommand): Admission? {
                proposed += command
                return local.propose(command)
            }
        }
        return VisitRegistry(chat, recording, guard, logQueue, pickColor = { NickColor.CYAN })
    }

    private val visits = registry(FloodGuard(clock = { Duration.ZERO }), logQueue, chat = chat)

    private fun logged(): List<String> {
        logQueue.close()
        runBlocking { logQueue.drain() }
        return logLines
    }

    @Test
    fun `a client that logged in gets a visit`() {
        val visit = visits.open(FakeSshClient("alice"))
        assertNotNull(visit)
        assertSame(visit, visits.visitOrNull(visit.user))
        assertEquals(listOf(visit), visits.all.toList())
    }

    @Test
    fun `a refused name is told why and closed with exit status 1 and logged`() {
        val hostile = FakeSshClient("ali\u0007ce", clientIp = "203.0.113.9")
        assertNull(visits.open(hostile))
        assertTrue(INVALID_NAME_NOTICE in hostile.takeSentText())
        assertEquals(1, hostile.closeStatus)
        assertTrue(logged().single().endsWith(";Drop;INVALID_NAME;203.0.113.9"))
    }

    @Test
    fun `a visit that broke a rule is logged and closed`() {
        val client = FakeSshClient("alice", clientIp = "203.0.113.7")
        val visit = visits.open(client)!!
        client.overflow = ClientOverflow.OUTPUT
        visit.sendOutput()
        visits.closeIfOver(visit)
        assertTrue(client.isClosed)
        assertNull(visits.visitOrNull(visit.user))
        assertTrue(logged().single().endsWith(";Drop;NOT_READING;203.0.113.7"))
    }

    @Test
    fun `a lost connection is logged with libssh's explanation`() {
        val client = FakeSshClient("alice", clientIp = "203.0.113.7")
        val visit = visits.open(client)!!
        client.endError = "Socket error: disconnected"
        client.hasEnded = true
        visits.closeIfOver(visit)
        assertTrue(logged().single().endsWith(";Lost;203.0.113.7;Socket error: disconnected"))
    }

    @Test
    fun `a lost connection that libssh did not explain is logged as such`() {
        val client = FakeSshClient("alice")
        val visit = visits.open(client)!!
        client.hasEnded = true
        visits.closeIfOver(visit)
        assertTrue(logged().single().endsWith(";Lost;203.0.113.7;no error"))
    }

    @Test
    fun `an explanation with a separator or a control character stays in its field`() {
        val client = FakeSshClient("alice")
        val visit = visits.open(client)!!
        client.endError = "bad;text\nmore"
        client.hasEnded = true
        visits.closeIfOver(visit)
        val line = logged().single()
        assertEquals(4, line.split(";").size, line)
        assertFalse('\n' in line, line)
    }

    @Test
    fun `a quit and a drop are not logged as lost`() {
        val quitting = FakeSshClient("bob")
        val quitter = visits.open(quitting)!!
        quitting.clientSends("/quit\r")
        quitter.processInput()
        quitter.sendOutput()
        quitting.hasEnded = true
        visits.closeIfOver(quitter)
        val dropped = FakeSshClient("carol")
        val drop = visits.open(dropped)!!
        dropped.overflow = ClientOverflow.OUTPUT
        drop.sendOutput()
        visits.closeIfOver(drop)
        assertTrue(logged().none { ";Lost;" in it }, logged().toString())
    }

    private fun leavesProposed() = proposed.filterIsInstance<ChatCommand.LeaveChat>()

    private fun lostVisit(name: String): Visit {
        val client = FakeSshClient(name)
        val visit = visits.open(client)!!
        client.hasEnded = true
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
        val client = FakeSshClient("alice")
        val visit = visits.open(client)!!
        client.clientSends("/quit\r")
        visit.processInput()
        visit.sendOutput()
        visits.closeIfOver(visit)
        assertNull(chat.userOrNull("SHA256:alice"), "the person is still in the chat")
        assertEquals(false, client.isClosed, "the client has not closed the connection yet")
        assertEquals(listOf(visit), visits.all.toList())
    }

    @Test
    fun `the leave is proposed once however many times the visit is seen`() {
        val client = FakeSshClient("alice")
        val visit = visits.open(client)!!
        client.clientSends("/quit\r")
        visit.processInput()
        visit.sendOutput()
        repeat(3) { visits.closeIfOver(visit) } // while the client closes
        client.hasEnded = true
        visits.closeIfOver(visit)
        assertEquals(listOf(ChatCommand.LeaveChat("SHA256:alice")), leavesProposed())
        assertTrue(visits.all.isEmpty())
    }

    @Test
    fun `a quit leaves the chat at once`() {
        val client = FakeSshClient("alice")
        val visit = visits.open(client)!!
        client.clientSends("/quit\r")
        visit.processInput()
        visit.sendOutput()
        client.hasEnded = true
        visits.closeIfOver(visit)
        assertNull(chat.userOrNull("SHA256:alice"))
        assertEquals(1, leavesProposed().size, "a leave was proposed more than once")
    }

    @Test
    fun `a drop leaves the chat at once`() {
        val client = FakeSshClient("alice")
        val visit = visits.open(client)!!
        client.overflow = ClientOverflow.OUTPUT
        visit.sendOutput()
        visits.closeIfOver(visit)
        assertNull(chat.userOrNull("SHA256:alice"))
        assertEquals(1, leavesProposed().size, "a leave was proposed more than once")
    }

    @Test
    fun `a visit still going is left alone`() {
        val client = FakeSshClient("alice")
        val visit = visits.open(client)!!
        visits.closeIfOver(visit)
        assertEquals(false, client.isClosed)
        assertEquals(emptyList(), logged())
    }

    @Test
    fun `a shutdown tells everyone and closes every visit`() {
        val alice = FakeSshClient("alice")
        visits.open(alice)
        visits.shutDownAll()
        assertTrue("server shutting down" in alice.takeSentText())
        assertTrue(alice.isClosed)
        assertTrue(visits.all.isEmpty())
    }

    @Test
    fun `a different key is a different person`() {
        val alice = FakeSshClient("alice")
        visits.open(alice)
        visits.open(FakeSshClient("bob"))
        assertEquals(false, alice.isClosed)
        assertEquals(2, visits.all.size)
    }

    // A login, its end and a new login with the same key, under a guard that lets one message through: does the second one get through?
    private fun newLoginIsRefused(): Boolean {
        val guard = FloodGuard(clock = { Duration.ZERO }, burst = 1)
        val visits = registry(guard, logQueue)
        val first = FakeSshClient("alice")
        val second = FakeSshClient("alice")
        val firstVisit = visits.open(first)!!.also { first.clientSends("one\r"); it.processInput() }
        first.hasEnded = true
        visits.closeIfOver(firstVisit)
        visits.open(second)!!.also { second.clientSends("two\r"); it.processInput() }
        second.send()
        return TOO_MANY_MESSAGES in second.takeSentText()
    }

    @Test
    fun `the allowance is counted per key so a new login does not start afresh`() {
        assertEquals(true, newLoginIsRefused())
    }

    @Test
    fun `a join is proposed with the picked color`() {
        val first = visits.open(FakeSshClient("alice"))!!
        val joins = proposed.filterIsInstance<ChatCommand.Join>()
        assertEquals(listOf(NickColor.CYAN), joins.map { it.color })
        assertEquals(NickColor.CYAN, first.user.profile.color)
    }

    @Test
    fun `a nick that is taken is told with that nick and closed with exit status 1 and logged`() {
        visits.open(FakeSshClient("alice"))
        val second = FakeSshClient("ALICE", clientIp = "203.0.113.7")
        assertNull(visits.open(second))
        assertTrue("* name 'ALICE' is taken, please connect with another one" in second.takeSentText())
        assertEquals(1, second.closeStatus)
        assertTrue(logged().single().endsWith(";Drop;NAME_TAKEN;203.0.113.7"))
    }

    @Test
    fun `a key that is in the chat already is told and closed with exit status 1 and logged and the old visit is left alone`() {
        val old = FakeSshClient("alice")
        val oldVisit = visits.open(old)!!
        val again = FakeSshClient("alice", clientIp = "203.0.113.7")
        assertNull(visits.open(again))
        assertTrue(ALREADY_LOGGED_IN_NOTICE in again.takeSentText())
        assertEquals(1, again.closeStatus)
        assertTrue(logged().single().endsWith(";Drop;ALREADY_LOGGED_IN;203.0.113.7"))
        assertEquals(false, old.isClosed)
        assertEquals(listOf(oldVisit), visits.all.toList())
    }

    @Test
    fun `a refused client gets no visit and does not come into the chat`() {
        val bob = visits.open(FakeSshClient("bob"))!!
        bob.user.takeEvents()
        visits.open(FakeSshClient("ali\u0007ce"))
        assertEquals(listOf(bob), visits.all.toList())
        assertTrue(bob.user.takeEvents().isEmpty())
    }

    @Test
    fun `a person whose first visit is over can come in again with the same key`() {
        val firstClient = FakeSshClient("alice")
        val first = visits.open(firstClient)!!
        firstClient.hasEnded = true
        visits.closeIfOver(first)
        val second = visits.open(FakeSshClient("alice"))
        assertNotNull(second)
        assertEquals(listOf(second), visits.all.toList())
    }

}
