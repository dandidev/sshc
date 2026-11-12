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
        assertSame(session, sessions.sessionOrNull(session.user))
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
        assertNull(sessions.sessionOrNull(session.user))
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

    @Test
    fun `a new login with the same key tells the old session and closes it`() {
        val old = FakeSshClient("alice")
        sessions.open(old)
        sessions.open(FakeSshClient("alice"))
        assertTrue(LOGGED_IN_ELSEWHERE_NOTICE in old.takeSentText())
        assertTrue(old.isClosed)
    }

    @Test
    fun `a new login with the same key carries on as the same user with a new session`() {
        val oldSession = sessions.open(FakeSshClient("alice"))!!
        val newSession = sessions.open(FakeSshClient("alice"))!!
        assertSame(oldSession.user, newSession.user)
        assertSame(newSession, sessions.sessionOrNull(newSession.user))
        assertEquals(listOf(newSession), sessions.all.toList())
    }

    @Test
    fun `a new login with the same key is not seen by the others`() {
        val bob = FakeSshClient("bob")
        val bobSession = sessions.open(bob)!!
        sessions.open(FakeSshClient("alice"))
        bobSession.user.takeEvents()
        sessions.open(FakeSshClient("alice"))
        assertTrue(bobSession.user.takeEvents().isEmpty())
    }

    @Test
    fun `a new login is not logged as a drop`() {
        sessions.open(FakeSshClient("alice"))
        sessions.open(FakeSshClient("alice"))
        assertEquals(emptyList(), logged())
    }

    @Test
    fun `a different key is a different person`() {
        val alice = FakeSshClient("alice")
        sessions.open(alice)
        sessions.open(FakeSshClient("bob"))
        assertEquals(false, alice.isClosed)
        assertEquals(2, sessions.all.size)
    }

    // A login and a new login with the same key, under a guard that lets one message through: does the second one get through?
    private fun newLoginIsRefused(counting: FloodCounting? = null): Boolean {
        val guard = FloodGuard(clock = { Duration.ZERO }, burst = 1)
        val sessions = if (counting == null) Sessions(Chat(onEvents = {}), guard, logQueue) else Sessions(Chat(onEvents = {}), guard, logQueue, counting)
        val first = FakeSshClient("alice")
        val second = FakeSshClient("alice")
        sessions.open(first)!!.also { first.clientSends("one\r"); it.processInput() }
        sessions.open(second)!!.also { second.clientSends("two\r"); it.processInput() }
        second.send()
        return TOO_MANY_MESSAGES in second.takeSentText()
    }

    @Test
    fun `counting per session gives a new login a fresh allowance`() {
        assertEquals(false, newLoginIsRefused(FloodCounting.PER_SESSION))
    }

    @Test
    fun `counting per key carries the allowance over to a new login`() {
        assertEquals(true, newLoginIsRefused(FloodCounting.PER_KEY))
    }

    @Test
    fun `by default the allowance is counted per key`() {
        assertEquals(true, newLoginIsRefused())
    }
}
