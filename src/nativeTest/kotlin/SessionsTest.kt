package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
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
class SessionsTest {
    private val logLines = mutableListOf<String>()
    private val logQueue = LogQueue(output = { logLines += it })
    private val sessions = Sessions(Chat(onEvents = {}), FloodGuard(clock = { Duration.ZERO }), logQueue)

    private fun logged(): List<String> {
        logQueue.close()
        runBlocking { logQueue.drain() }
        return logLines
    }

    @Test
    fun `a client that logged in gets a session`() {
        val session = sessions.open(FakeSshClient("alice"))
        assertNotNull(session)
        assertSame(session, sessions.sessionOrNull(session.member))
        assertEquals(listOf(session), sessions.all.toList())
    }

    @Test
    fun `a refused name is told why and closed with exit status 1 and logged`() {
        val hostile = FakeSshClient("ali\u0007ce", clientIp = "203.0.113.9")
        assertNull(sessions.open(hostile))
        assertTrue(INVALID_NAME_NOTICE in hostile.takeSentText())
        assertEquals(1, hostile.closeStatus)
        assertTrue(logged().single().endsWith(";Drop;INVALID_NAME;203.0.113.9"))
    }

    @Test
    fun `a session that broke a rule is logged and closed`() {
        val client = FakeSshClient("alice", clientIp = "203.0.113.7")
        val session = sessions.open(client)!!
        client.overflow = ClientOverflow.OUTPUT
        session.sendOutput()
        sessions.closeIfOver(session)
        assertTrue(client.isClosed)
        assertNull(sessions.sessionOrNull(session.member))
        assertTrue(logged().single().endsWith(";Drop;NOT_READING;203.0.113.7"))
    }

    @Test
    fun `a session still going is left alone`() {
        val client = FakeSshClient("alice")
        val session = sessions.open(client)!!
        sessions.closeIfOver(session)
        assertEquals(false, client.isClosed)
        assertEquals(emptyList(), logged())
    }

    @Test
    fun `a shutdown tells everyone and closes every session`() {
        val alice = FakeSshClient("alice")
        sessions.open(alice)
        sessions.shutDownAll()
        assertTrue("server shutting down" in alice.takeSentText())
        assertTrue(alice.isClosed)
        assertTrue(sessions.all.isEmpty())
    }

    // Two sessions with the same key, under a guard that lets one message through: does the second one get through?
    private fun secondSessionIsRefused(counting: FloodCounting): Boolean {
        val sessions = Sessions(Chat(onEvents = {}), FloodGuard(clock = { Duration.ZERO }, burst = 1), logQueue, counting)
        val first = FakeSshClient("alice")
        val second = FakeSshClient("alice")
        sessions.open(first)!!.also { first.clientSends("one\r"); it.processInput() }
        sessions.open(second)!!.also { second.clientSends("two\r"); it.processInput() }
        second.send()
        return TOO_MANY_MESSAGES in second.takeSentText()
    }

    @Test
    fun `counting per session keeps sessions with the same key apart`() {
        assertEquals(false, secondSessionIsRefused(FloodCounting.PER_SESSION))
    }

    @Test
    fun `counting per key makes sessions with the same key share it`() {
        assertEquals(true, secondSessionIsRefused(FloodCounting.PER_KEY))
    }
}
