package io.github.dandidev.sshc.load.model

import io.github.dandidev.sshc.load.DeliveryLedger
import io.github.dandidev.sshc.load.client.ClientEvent
import io.github.dandidev.sshc.load.client.LeaveCause
import io.github.dandidev.sshc.view.TOO_MANY_MESSAGES_NOTICE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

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
        assertEquals(0L, ledger.stats().delivered)
    }

    @Test
    fun `the lines said are counted`() {
        join("alice", "bob", "carol")
        said("alice", "one")
        said("carol", "two")
        assertEquals(2, expectations.messageCount)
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
    fun `a client that left is no longer expected to hear the room`() {
        join("alice", "bob")
        expectations.onEvent(ClientEvent.Left("alice", LeaveCause.QUIT))
        said("bob", "back")
        assertEquals(listOf(1L, 0L), listOf(ledger.stats().sent, ledger.stats().expected), "bob is alone in the room")
    }

    @Test
    fun `a message that the server refused for its limit is not expected any more`() {
        join("alice", "bob")
        said("alice", "too many")
        expectations.onLine("alice", TOO_MANY_MESSAGES_NOTICE)
        assertEquals(listOf(1L, 0L), listOf(ledger.stats().refused, ledger.stats().expected))
    }
}
