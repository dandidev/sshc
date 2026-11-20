package io.github.dandidev.sshc.load.model

import io.github.dandidev.sshc.TOO_MANY_MESSAGES
import io.github.dandidev.sshc.load.DeliveryLedger
import io.github.dandidev.sshc.load.client.ClientEvent
import io.github.dandidev.sshc.load.client.LeaveCause
import io.github.dandidev.sshc.load.script.Destination
import io.github.dandidev.sshc.load.script.NOTE_LINE
import io.github.dandidev.sshc.load.script.OPENING_LINE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ExpectationsTest {
    private val names = listOf("alice", "bob", "carol")
    private val ledger = DeliveryLedger(users = names.size)
    private var now = Duration.ZERO
    private val expectations = Expectations(names, nickOf = { it }, ledger = ledger, clock = { now })

    private fun join(vararg clients: String) = clients.forEach {
        expectations.loggedIn(it)
        expectations.onEvent(ClientEvent.Joined(it))
    }

    private fun said(client: String, text: String) = expectations.onEvent(ClientEvent.Said(client, text))

    private fun saidPrivately(client: String, to: String, text: String) = expectations.onEvent(ClientEvent.SaidPrivately(client, to, text))

    @Test
    fun `a line said in the room is expected at everyone else in it and its latency is told when it arrives`() {
        join("alice", "bob", "carol")
        said("alice", "hi")
        now = 7.milliseconds
        assertEquals(7.milliseconds, expectations.onLine("bob", "alice: hi"))
        assertEquals(7.milliseconds, expectations.onLine("carol", "alice: hi"))
        val stats = ledger.stats()
        assertEquals(listOf(1L, 2L, 2L, 0L), listOf(stats.sent, stats.expected, stats.delivered, stats.missing))
    }

    @Test
    fun `a line from a person who is no bot is not counted`() {
        join("alice", "bob")
        said("alice", "hi")
        assertNull(expectations.onLine("bob", "dave: hi"))
        assertEquals(0, ledger.stats().extra)
    }

    @Test
    fun `the lines that open a room and the notes are not counted when they are shown`() {
        join("alice", "bob")
        saidPrivately("alice", "bob", OPENING_LINE)
        saidPrivately("bob", "alice", OPENING_LINE)
        assertNull(expectations.onLine("alice", "@bob bob: $OPENING_LINE"))
        assertNull(expectations.onLine("bob", "@alice alice: $NOTE_LINE"))
        assertEquals(0, ledger.stats().extra)
        assertEquals(0, ledger.stats().sent)
    }

    @Test
    fun `a private line is expected as text at the one who is in the room and nowhere else`() {
        join("alice", "bob", "carol")
        saidPrivately("alice", "bob", OPENING_LINE)
        saidPrivately("bob", "alice", OPENING_LINE)
        saidPrivately("alice", "bob", "titok")
        val stats = ledger.stats()
        assertEquals(listOf(1L, 1L), listOf(stats.privateSent, stats.expected))
        assertEquals(0.milliseconds, expectations.onLine("bob", "@alice alice: titok"))
        said("carol", "hi")
        assertEquals(1L, ledger.stats().expected, "nobody is left in the room for carol's line")
    }

    @Test
    fun `the messages and the open rooms are counted without the opening lines and the notes`() {
        join("alice", "bob", "carol")
        saidPrivately("alice", "bob", OPENING_LINE)
        saidPrivately("bob", "alice", OPENING_LINE)
        saidPrivately("carol", "alice", NOTE_LINE)
        said("carol", "hi")
        saidPrivately("alice", "bob", "titok")
        assertEquals(2, expectations.messageCount)
        assertEquals(2, expectations.openRoomCount)
    }

    @Test
    fun `a private line that reaches the one it was written to before the model had it in the room is early and no stray`() {
        join("alice", "bob")
        saidPrivately("alice", "bob", OPENING_LINE)
        saidPrivately("alice", "bob", "titok")
        assertEquals(0, ledger.stats().privateSent, "bob was not in the room, so only a notice was expected")
        assertNull(expectations.onLine("bob", "@alice alice: titok"))
        assertEquals(listOf(1L, 0L), listOf(ledger.stats().privateEarly, ledger.stats().privateExtra))
    }

    @Test
    fun `a note is expected as a notice at its target and counted when the notice comes`() {
        join("alice", "bob")
        saidPrivately("alice", "bob", NOTE_LINE)
        assertEquals(1, ledger.stats().notesSent)
        assertNull(expectations.onLine("bob", "* @alice wrote to you"))
        assertEquals(1, ledger.stats().notesDelivered)
    }

    @Test
    fun `whoever has written a note is not expected to hear the room until the server says it is back`() {
        join("alice", "bob", "carol")
        saidPrivately("alice", "bob", NOTE_LINE)
        expectations.onEvent(ClientEvent.WentTo("alice", Destination.Main))
        said("carol", "while away")
        assertEquals(1, ledger.stats().expected, "only bob")
        expectations.onLine("alice", "* you are in #main")
        said("carol", "back")
        assertEquals(3, ledger.stats().expected, "bob and, again, alice")
    }

    @Test
    fun `what is on its way to a client that goes to a private room is no loss`() {
        join("alice", "bob", "carol")
        said("carol", "in flight")
        expectations.onLine("alice", "carol: in flight")
        saidPrivately("bob", "alice", OPENING_LINE)
        val stats = ledger.stats()
        assertEquals(listOf(0L, 1L), listOf(stats.missing, stats.leftBeforeArrival))
        assertTrue(stats.isClean)
    }

    @Test
    fun `what is on its way to a client whose connection closed is no loss`() {
        join("alice", "bob", "carol")
        said("carol", "in flight")
        expectations.onEvent(ClientEvent.Left("bob", LeaveCause.QUIT))
        expectations.onEvent(ClientEvent.Closed("bob"))
        expectations.onLine("alice", "carol: in flight")
        val stats = ledger.stats()
        assertEquals(listOf(0L, 1L), listOf(stats.missing, stats.leftBeforeArrival))
    }

    @Test
    fun `the one brought back to the room when the other left ignores the history it is shown`() {
        join("alice", "bob", "carol")
        saidPrivately("alice", "bob", OPENING_LINE)
        saidPrivately("bob", "alice", OPENING_LINE)
        said("carol", "one")
        expectations.onEvent(ClientEvent.Left("alice", LeaveCause.QUIT))
        expectations.onEvent(ClientEvent.Closed("alice"))
        assertNull(expectations.onLine("bob", "carol: one"), "the history shown to bob when the room closed")
        assertEquals(listOf(0L, 0L), listOf(ledger.stats().duplicates, ledger.stats().extra))
        assertTrue(ledger.stats().isClean)
    }

    @Test
    fun `after a crash the one in the room is brought back only when the grace is over`() {
        val graceful = Expectations(names, nickOf = { it }, ledger = ledger, clock = { now }, lostGrace = 30.seconds)
        listOf("alice", "bob", "carol").forEach { graceful.loggedIn(it); graceful.onEvent(ClientEvent.Joined(it)) }
        graceful.onEvent(ClientEvent.SaidPrivately("alice", "bob", OPENING_LINE))
        graceful.onEvent(ClientEvent.SaidPrivately("bob", "alice", OPENING_LINE))
        graceful.onEvent(ClientEvent.Said("carol", "one"))
        graceful.onEvent(ClientEvent.Left("alice", LeaveCause.VANISH))
        graceful.onEvent(ClientEvent.Closed("alice"))
        now = 29.seconds
        graceful.advance(now)
        graceful.onEvent(ClientEvent.Said("carol", "two"))
        assertEquals(0L, ledger.stats().expected, "bob is still in the room with the one who crashed")
        now = 30.seconds
        graceful.advance(now)
        assertNull(graceful.onLine("bob", "carol: one"), "the history shown to bob when it is brought back")
        assertEquals(0, ledger.stats().duplicates)
    }

    @Test
    fun `a client whose connection was lost can still be written to until the grace is over`() {
        val graceful = Expectations(names, nickOf = { it }, ledger = ledger, clock = { now }, lostGrace = 30.seconds)
        listOf("alice", "bob").forEach { graceful.loggedIn(it); graceful.onEvent(ClientEvent.Joined(it)) }
        graceful.onEvent(ClientEvent.Left("alice", LeaveCause.RESET))
        graceful.onEvent(ClientEvent.Closed("alice"))
        graceful.onEvent(ClientEvent.SaidPrivately("bob", "alice", OPENING_LINE)) // the server still has alice
        assertEquals(1, graceful.openRoomCount)
        now = 30.seconds
        graceful.advance(now)
        graceful.onEvent(ClientEvent.SaidPrivately("bob", "alice", OPENING_LINE)) // and does not any more
        graceful.onEvent(ClientEvent.Said("bob", "alone"))
        assertEquals(0, graceful.openRoomCount)
    }

    @Test
    fun `where the server took a client into a room that the model thought it refused the notices set the model right`() {
        join("alice", "bob")
        expectations.onEvent(ClientEvent.Left("alice", LeaveCause.QUIT))
        saidPrivately("bob", "alice", OPENING_LINE) // the model has no alice, the server still had her
        assertEquals(0, expectations.openRoomCount)
        expectations.onLine("bob", "* you are in @alice")
        assertEquals(1, expectations.openRoomCount)
        said("bob", "in the room")
        assertEquals(0L, ledger.stats().expected, "nobody to hear a private line, and no room line")
        expectations.onLine("bob", "* you are in #main")
        assertEquals(0, expectations.openRoomCount, "alice is gone, so the room is")
    }

    @Test
    fun `a quit takes the client out of the chat at once whatever the grace`() {
        val graceful = Expectations(names, nickOf = { it }, ledger = ledger, clock = { now }, lostGrace = 30.seconds)
        listOf("alice", "bob").forEach { graceful.loggedIn(it); graceful.onEvent(ClientEvent.Joined(it)) }
        graceful.onEvent(ClientEvent.SaidPrivately("alice", "bob", OPENING_LINE))
        graceful.onEvent(ClientEvent.SaidPrivately("bob", "alice", OPENING_LINE))
        graceful.onEvent(ClientEvent.Left("alice", LeaveCause.QUIT))
        graceful.onEvent(ClientEvent.Said("bob", "back"))
        assertEquals(listOf(1L, 0L), listOf(ledger.stats().sent, ledger.stats().expected), "bob is in the main room again, alone")
    }

    @Test
    fun `a message that the server refused for its limit is not expected any more`() {
        join("alice", "bob")
        said("alice", "too many")
        expectations.onLine("alice", TOO_MANY_MESSAGES)
        assertEquals(listOf(1L, 0L), listOf(ledger.stats().refused, ledger.stats().expected))
    }
}
