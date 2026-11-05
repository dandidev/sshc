package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

private const val ALICE = 0
private const val BOB = 1
private const val CAROL = 2

class DeliveryLedgerTest {
    private val ledger = DeliveryLedger(users = 3)

    private fun send(sequence: Int, text: String = "line $sequence", recipients: Set<Int> = setOf(BOB, CAROL)) =
        ledger.recordSent(sequence, ALICE, text, (sequence * 1000).milliseconds, recipients)

    private fun receive(receiver: Int, sequence: Int, text: String = "line $sequence") =
        ledger.recordReceived(receiver, ALICE, text, (sequence * 1000 + 3).milliseconds)

    @Test
    fun `a message everyone got leaves nothing behind and gives its latency`() {
        send(0)
        assertEquals(3.milliseconds, receive(BOB, 0))
        assertEquals(3.milliseconds, receive(CAROL, 0))
        assertTrue(ledger.isSettled)
        val stats = ledger.stats()
        assertEquals(listOf(1L, 2L, 2L, 0L), listOf(stats.sent, stats.expected, stats.delivered, stats.missing))
        assertTrue(stats.isClean)
    }

    @Test
    fun `a recipient that never got it counts as missing`() {
        send(0)
        receive(BOB, 0)
        assertFalse(ledger.isSettled)
        assertEquals(1, ledger.stats().missing)
        assertFalse(ledger.stats().isClean)
    }

    @Test
    fun `a message arriving twice is a duplicate before and after everyone has it`() {
        send(0)
        receive(BOB, 0)
        assertNull(receive(BOB, 0))
        receive(CAROL, 0)
        assertNull(receive(CAROL, 0))
        assertEquals(2, ledger.stats().duplicates)
    }

    @Test
    fun `an older message after a newer one is reordered`() {
        send(0)
        send(1)
        receive(BOB, 1)
        receive(BOB, 0)
        assertEquals(1, ledger.stats().reordered)
    }

    @Test
    fun `someone who joined while it was on its way is not expected and not a fault`() {
        send(0, recipients = setOf(BOB))
        assertNull(receive(CAROL, 0))
        receive(BOB, 0)
        assertEquals(1, ledger.stats().extra)
        assertTrue(ledger.stats().isClean)
    }

    @Test
    fun `someone who joined gets it after all the expected ones and that is extra too`() {
        send(0, recipients = setOf(BOB))
        receive(BOB, 0)
        assertNull(receive(CAROL, 0))
        assertEquals(1, ledger.stats().extra)
        assertEquals(0, ledger.stats().duplicates)
    }

    @Test
    fun `a line nobody sent is extra as when a person types`() {
        assertNull(ledger.recordReceived(BOB, ALICE, "something else", 5.milliseconds))
        assertEquals(1, ledger.stats().extra)
    }

    @Test
    fun `a text said again stands for its newest message`() {
        send(0, text = "same")
        receive(BOB, 0, text = "same")
        receive(CAROL, 0, text = "same")
        send(48, text = "same")
        assertEquals(3.milliseconds, receive(BOB, 48, text = "same"))
        assertEquals(0, ledger.stats().duplicates)
    }

    @Test
    fun `a message with no recipients is sent but expects nothing`() {
        send(0, recipients = emptySet())
        assertTrue(ledger.isSettled)
        assertEquals(0, ledger.stats().expected)
    }
}
