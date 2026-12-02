package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.FakeClient
import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.RecordingChat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.TOO_MANY_MESSAGES_NOTICE
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** The visits in progress, with the doorman before them: what reaches which one, and what is left once one ends. */
class ReceptionTest {
    private val logLines = mutableListOf<String>()
    private val chat = RecordingChat()
    private val ssh = FakeSshServer()

    // The doorman and the reception, as the event loop joins them: a login meets the doorman first.
    private inner class House(guard: FloodGuard) {
        private val doorman = Doorman(ssh, chat, chat.events, guard)
        private val reception = Reception()

        fun handle(event: ConnectionEvent) {
            if (event is ConnectionEvent.LoggedIn) doorman.admitOrNull(event.client)?.let(reception::checkIn)
            else reception.handle(event)
        }

        fun show(events: Map<Presence, List<ChatEvent>>) = reception.show(events)

        fun shutDown() = reception.shutDown()
    }

    private val visits = House(FloodGuard(clock = { Duration.ZERO }))

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    // Every line logged since the test began.
    private fun logged(): List<String> = logLines.also { it += takeLogged() }

    private fun leaves() = logged().filter { " leave " in it }

    private fun said() = chat.applied.filterIsInstance<ChatCommand.Say>().map { it.text }

    private fun leavesApplied() = chat.applied.filterIsInstance<ChatCommand.LeaveChat>()

    private fun loggedIn(name: String): FakeClient = ssh.client(name).also { visits.handle(it.loggedIn) }

    @Test
    fun `what a client that logged in sends reaches its visit`() {
        val alice = loggedIn("alice")
        visits.handle(alice.sends("hello\r"))
        assertEquals(listOf("hello"), said())
        assertEquals(false, alice.isClosed)
        assertEquals(emptyList(), leaves())
    }

    @Test
    fun `each person is shown their own events`() {
        val alice = loggedIn("alice")
        val bob = loggedIn("bob")
        visits.show(chat.events.takeAll())
        assertTrue("Welcome, " in alice.takeSentText())
        bob.takeSentText()
        visits.handle(alice.sends("hello\r"))
        alice.takeSentText()
        visits.show(chat.events.takeAll())
        assertTrue("hello" in bob.takeSentText())
        assertEquals("", alice.takeSentText())
    }

    @Test
    fun `a refused client's input never reaches the chat`() {
        loggedIn("bob")
        val hostile = loggedIn("ali\u0007ce")
        visits.handle(hostile.sends("hello\r"))
        assertEquals(emptyList(), said())
    }

    @Test
    fun `a lost connection closes the visit and the person leaves the chat at once`() {
        val alice = loggedIn("alice")
        visits.handle(alice.ends())
        assertTrue(alice.isClosed)
        assertEquals(listOf(ChatCommand.LeaveChat(alice.id.presence())), leavesApplied())
    }

    @Test
    fun `a quit leaves the chat and closes the client at once`() {
        val alice = loggedIn("alice")
        visits.handle(alice.sends("/quit\r"))
        assertTrue(alice.isClosed)
        assertEquals(0, alice.closeStatus)
        assertEquals(1, leavesApplied().size, "the chat was given a leave more than once")
    }

    @Test
    fun `a drop leaves the chat at once and is logged`() {
        val alice = loggedIn("alice")
        visits.handle(alice.overflows(Buffer.OUTPUT))
        assertTrue(alice.isClosed)
        assertEquals(1, leavesApplied().size, "the chat was given a leave more than once")
        assertEquals("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave dropped, not reading", leaves().single())
    }

    @Test
    fun `what comes from a client whose visit is over is ignored`() {
        val alice = loggedIn("alice")
        visits.handle(alice.ends())
        visits.handle(alice.sends("late\r"))
        visits.handle(alice.ends())
        assertEquals(emptyList(), said())
        assertEquals(1, leaves().size, "$logLines")
    }

    @Test
    fun `a shutdown tells everyone and closes every visit`() {
        val alice = loggedIn("alice")
        val bob = loggedIn("bob")
        visits.shutDown()
        for (client in listOf(alice, bob)) {
            assertTrue("server shutting down" in client.takeSentText())
            assertTrue(client.isClosed)
        }
    }

    @Test
    fun `a shutdown logs a leave for every visit and has each person leave the chat`() {
        loggedIn("alice")
        loggedIn("bob")
        visits.shutDown()
        assertEquals(
            listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave server shutdown", "INFO 203.0.113.7:50001 SHA256:bob 'bob' leave server shutdown"),
            leaves(),
        )
        assertEquals(2, leavesApplied().size)
    }

    @Test
    fun `a shutdown leaves no visit behind`() {
        loggedIn("alice")
        visits.shutDown()
        visits.shutDown()
        assertEquals(1, leaves().size, "$logLines")
    }

    @Test
    fun `a nick change in the round the connection ends is logged before the leave`() {
        val alice = loggedIn("alice")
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
        val visits = House(FloodGuard(clock = { Duration.ZERO }, burst = 1))
        val first = ssh.client("alice")
        visits.handle(first.loggedIn)
        visits.handle(first.sends("one\r"))
        visits.handle(first.ends())
        val second = ssh.client("alice")
        visits.handle(second.loggedIn)
        visits.handle(second.sends("two\r"))
        assertTrue(TOO_MANY_MESSAGES_NOTICE in second.takeSentText())
    }

    @Test
    fun `a person whose first visit is over can come in again with the same key`() {
        val first = loggedIn("alice")
        visits.handle(first.ends())
        val second = loggedIn("alice")
        assertEquals(false, second.isClosed)
        visits.handle(second.sends("again\r"))
        assertEquals(listOf("again"), said())
    }

    @Test
    fun `a second login of a key leaves the first visit as it was`() {
        val first = loggedIn("alice")
        val again = loggedIn("alice")
        assertTrue(again.isClosed)
        visits.show(chat.events.takeAll())
        assertTrue("Welcome, " in first.takeSentText())
        visits.handle(first.sends("still\r"))
        assertEquals(listOf("still"), said())
        visits.handle(first.ends())
    }
}
