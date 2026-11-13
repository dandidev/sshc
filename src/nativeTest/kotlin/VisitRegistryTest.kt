package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.ssh.ClientOverflow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration

/** How a visit begins and ends: let in or refused, then logged and closed when it's over. */
class VisitRegistryTest {
    private val logLines = mutableListOf<String>()
    private val logQueue = LogQueue(output = { logLines += it })
    private val proposed = mutableListOf<ChatCommand>()

    private fun registry(guard: FloodGuard, logQueue: LogQueue, counting: FloodCounting = FloodCounting.PER_KEY): VisitRegistry {
        val chat = Chat(onEvents = {})
        val local = LocalCommandLog(chat)
        val recording = object : CommandLog {
            override fun propose(command: ChatCommand) {
                proposed += command
                local.propose(command)
            }
        }
        return VisitRegistry(chat, recording, guard, logQueue, counting, pickColor = { NickColor.CYAN })
    }

    private val visits = registry(FloodGuard(clock = { Duration.ZERO }), logQueue)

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
    fun `a new login with the same key tells the old visit and closes it`() {
        val old = FakeSshClient("alice")
        visits.open(old)
        visits.open(FakeSshClient("alice"))
        assertTrue(LOGGED_IN_ELSEWHERE_NOTICE in old.takeSentText())
        assertTrue(old.isClosed)
    }

    @Test
    fun `a new login with the same key carries on as the same user with a new visit`() {
        val oldVisit = visits.open(FakeSshClient("alice"))!!
        val newVisit = visits.open(FakeSshClient("alice"))!!
        assertSame(oldVisit.user, newVisit.user)
        assertSame(newVisit, visits.visitOrNull(newVisit.user))
        assertEquals(listOf(newVisit), visits.all.toList())
    }

    @Test
    fun `a new login with the same key is not seen by the others`() {
        val bob = FakeSshClient("bob")
        val bobVisit = visits.open(bob)!!
        visits.open(FakeSshClient("alice"))
        bobVisit.user.takeEvents()
        visits.open(FakeSshClient("alice"))
        assertTrue(bobVisit.user.takeEvents().isEmpty())
    }

    @Test
    fun `a new login is not logged as a drop`() {
        visits.open(FakeSshClient("alice"))
        visits.open(FakeSshClient("alice"))
        assertEquals(emptyList(), logged())
    }

    @Test
    fun `a different key is a different person`() {
        val alice = FakeSshClient("alice")
        visits.open(alice)
        visits.open(FakeSshClient("bob"))
        assertEquals(false, alice.isClosed)
        assertEquals(2, visits.all.size)
    }

    // A login and a new login with the same key, under a guard that lets one message through: does the second one get through?
    private fun newLoginIsRefused(counting: FloodCounting? = null): Boolean {
        val guard = FloodGuard(clock = { Duration.ZERO }, burst = 1)
        val visits = if (counting == null) registry(guard, logQueue) else registry(guard, logQueue, counting)
        val first = FakeSshClient("alice")
        val second = FakeSshClient("alice")
        visits.open(first)!!.also { first.clientSends("one\r"); it.processInput() }
        visits.open(second)!!.also { second.clientSends("two\r"); it.processInput() }
        second.send()
        return TOO_MANY_MESSAGES in second.takeSentText()
    }

    @Test
    fun `counting per visit gives a new login a fresh allowance`() {
        assertEquals(false, newLoginIsRefused(FloodCounting.PER_VISIT))
    }

    @Test
    fun `counting per key carries the allowance over to a new login`() {
        assertEquals(true, newLoginIsRefused(FloodCounting.PER_KEY))
    }

    @Test
    fun `by default the allowance is counted per key`() {
        assertEquals(true, newLoginIsRefused())
    }

    @Test
    fun `a join is proposed with the picked color and a join id of its own`() {
        val first = visits.open(FakeSshClient("alice"))!!
        visits.open(FakeSshClient("alice"))
        val joins = proposed.filterIsInstance<ChatCommand.Join>()
        assertEquals(listOf(NickColor.CYAN, NickColor.CYAN), joins.map { it.color })
        assertEquals(2, joins.map { it.joinId }.toSet().size)
        assertEquals(NickColor.CYAN, first.user.profile.color)
    }

    @Test
    fun `a refused name proposes nothing`() {
        runCatching { visits.open(FakeSshClient("ali\u0007ce")) } // only so that a join proposed by mistake shows below
        assertTrue(proposed.isEmpty(), "proposed: $proposed")
    }
}
