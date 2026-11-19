package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val ALICE = 0
private const val BOB = 1
private const val CAROL = 2
private const val DAVE = 3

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
    fun `with nothing missing there is nothing to break down`() {
        send(0)
        receive(BOB, 0)
        receive(CAROL, 0)
        assertEquals(MissingBreakdown.NONE, ledger.missingBreakdown())
    }

    @Test
    fun `the missing deliveries are counted by receiver sender and text`() {
        ledger.recordSent(0, ALICE, "a", 0.milliseconds, setOf(BOB, CAROL))
        ledger.recordReceived(BOB, ALICE, "a", 3.milliseconds)
        ledger.recordSent(1, BOB, "b", 1000.milliseconds, setOf(ALICE, CAROL))
        val breakdown = ledger.missingBreakdown()
        assertEquals(listOf(CAROL to 2L, ALICE to 1L), breakdown.byReceiver.map { it.receiver to it.missing })
        assertEquals(mapOf(ALICE to 1L, BOB to 2L), breakdown.bySender)
        assertEquals(mapOf("a" to 1L, "b" to 2L), breakdown.byText)
    }

    @Test
    fun `a message nobody got is lost to all and one only some got is lost to some`() {
        ledger.recordSent(0, ALICE, "a", 0.milliseconds, setOf(BOB, CAROL))
        ledger.recordSent(1, ALICE, "b", 1000.milliseconds, setOf(BOB, CAROL))
        ledger.recordReceived(BOB, ALICE, "b", 1003.milliseconds)
        val breakdown = ledger.missingBreakdown()
        assertEquals(1, breakdown.lostToAll)
        assertEquals(1, breakdown.lostToSome)
    }

    @Test
    fun `missing deliveries are counted by the minute of the run they were sent in`() {
        ledger.recordSent(0, ALICE, "a", 30.seconds, setOf(BOB))
        ledger.recordSent(1, ALICE, "b", 90.seconds, setOf(BOB, CAROL))
        assertEquals(mapOf(0 to 1L, 1 to 2L), ledger.missingBreakdown().byMinute)
    }

    @Test
    fun `a receiver that missed every message in a stretch is one block and one that missed some is not`() {
        repeat(5) { ledger.recordSent(it, ALICE, "line $it", (it * 1000).milliseconds, setOf(BOB, CAROL)) }
        listOf(0, 4).forEach { ledger.recordReceived(BOB, ALICE, "line $it", (it * 1000 + 3).milliseconds) }
        listOf(0, 2, 4).forEach { ledger.recordReceived(CAROL, ALICE, "line $it", (it * 1000 + 3).milliseconds) }
        val gaps = ledger.missingBreakdown().byReceiver.associateBy { it.receiver }
        assertEquals(ReceiverGap(BOB, 3, 1000.milliseconds, 3000.milliseconds, isOneBlock = true), gaps.getValue(BOB))
        assertEquals(ReceiverGap(CAROL, 2, 1000.milliseconds, 3000.milliseconds, isOneBlock = false), gaps.getValue(CAROL))
    }

    @Test
    fun `the first few lines nobody expected are kept as samples`() {
        repeat(7) { ledger.recordReceived(BOB, ALICE, "unknown $it", (it * 1000).milliseconds, isPrivate = it == 1) }
        val samples = ledger.extraSamples()
        assertEquals(5, samples.size)
        assertEquals(ExtraSample(BOB, ALICE, "unknown 0", isPrivate = false, at = 0.milliseconds), samples.first())
        assertEquals(listOf("unknown 0", "unknown 1", "unknown 2", "unknown 3", "unknown 4"), samples.map { it.text })
        assertTrue(samples[1].isPrivate)
    }

    @Test
    fun `a message the server refused is no longer expected and is counted as refused`() {
        send(0)
        assertTrue(ledger.recordRefused(ALICE))
        val stats = ledger.stats()
        assertEquals(listOf(1L, 0L, 0L, 0L, 1L), listOf(stats.sent, stats.expected, stats.delivered, stats.missing, stats.refused))
        assertTrue(ledger.isSettled)
        assertFalse(stats.isClean, "a run in which the server refused a message is not clean")
    }

    @Test
    fun `the refusal is of the sender's newest message and only if nobody has got it`() {
        send(0)
        send(1)
        receive(BOB, 0)
        assertTrue(ledger.recordRefused(ALICE))
        assertEquals(3.milliseconds, receive(CAROL, 0), "the older message is still expected")
        assertNull(receive(BOB, 1), "the refused one arriving anyway is no delivery")
        assertFalse(ledger.recordRefused(ALICE), "the newest is refused already, and the older one has been delivered")
        assertEquals(1, ledger.stats().refused)
    }

    @Test
    fun `a refusal when the sender has sent nothing or the newest has arrived is not matched`() {
        assertFalse(ledger.recordRefused(BOB))
        send(0)
        receive(BOB, 0)
        assertFalse(ledger.recordRefused(ALICE), "the notice must be of something else, such as an opening line")
        assertEquals(0, ledger.stats().refused)
    }

    @Test
    fun `a private message is expected only at its partner and counted as private`() {
        ledger.recordSent(0, ALICE, "hush", 0.milliseconds, setOf(BOB), isPrivate = true)
        assertEquals(3.milliseconds, ledger.recordReceived(BOB, ALICE, "hush", 3.milliseconds, isPrivate = true))
        assertNull(ledger.recordReceived(CAROL, ALICE, "hush", 4.milliseconds, isPrivate = true))
        val stats = ledger.stats()
        // Carol reading it is one extra, which a run doesn't call unclean, but the report shows.
        assertEquals(listOf(1L, 1L, 1L, 1L, 1L), listOf(stats.sent, stats.expected, stats.delivered, stats.extra, stats.privateDelivered))
        assertEquals(1L, stats.privateSent)
        assertTrue(stats.isClean)
    }

    @Test
    fun `a private message that shows as a line of the main room is no delivery`() {
        ledger.recordSent(0, ALICE, "hush", 0.milliseconds, setOf(BOB), isPrivate = true)
        assertNull(ledger.recordReceived(BOB, ALICE, "hush", 3.milliseconds, isPrivate = false))
        assertEquals(1, ledger.stats().missing)
        assertEquals(1, ledger.stats().extra)
        assertFalse(ledger.stats().isClean)
    }

    @Test
    fun `a message of the main room that shows as a private line is no delivery`() {
        send(0)
        assertNull(ledger.recordReceived(BOB, ALICE, "line 0", 3.milliseconds, isPrivate = true))
        assertEquals(2, ledger.stats().missing)
        assertEquals(1, ledger.stats().extra)
    }

    @Test
    fun `a private line nobody should have is counted as private extra and a main one is not`() {
        ledger.recordSent(0, ALICE, "hush", 0.milliseconds, setOf(BOB), isPrivate = true)
        ledger.recordReceived(CAROL, ALICE, "hush", 3.milliseconds, isPrivate = true) // read by the wrong person
        ledger.recordReceived(BOB, ALICE, "unknown", 3.milliseconds, isPrivate = true) // a line that was never sent
        assertEquals(2, ledger.stats().privateExtra)
        ledger.recordReceived(BOB, ALICE, "unknown too", 4.milliseconds) // a main line, as from one who joined meanwhile
        assertEquals(2, ledger.stats().privateExtra)
        assertEquals(3, ledger.stats().extra)
    }

    @Test
    fun `a private message that shows as a main line is private extra`() {
        ledger.recordSent(0, ALICE, "hush", 0.milliseconds, setOf(BOB), isPrivate = true)
        ledger.recordReceived(BOB, ALICE, "hush", 3.milliseconds, isPrivate = false)
        assertEquals(1, ledger.stats().privateExtra)
    }

    @Test
    fun `private and main messages are counted apart`() {
        send(0)
        ledger.recordSent(1, ALICE, "hush", 1000.milliseconds, setOf(BOB), isPrivate = true)
        val stats = ledger.stats()
        assertEquals(listOf(2L, 3L), listOf(stats.sent, stats.expected))
        assertEquals(1L, stats.privateSent)
        assertEquals(0L, stats.privateDelivered)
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

    // Two senders and two receivers: the order of the room is the one in which the messages first arrive.
    private class TwoSenders {
        val ledger = DeliveryLedger(users = 4)
        private val receivers = setOf(CAROL, DAVE)

        init {
            ledger.recordSent(0, ALICE, "from alice", 1000.milliseconds, receivers)
            ledger.recordSent(1, BOB, "from bob", 1001.milliseconds, receivers)
        }

        fun receiveAlice(receiver: Int) = ledger.recordReceived(receiver, ALICE, "from alice", 1010.milliseconds)

        fun receiveBob(receiver: Int) = ledger.recordReceived(receiver, BOB, "from bob", 1010.milliseconds)
    }

    @Test
    fun `two senders arriving in the opposite order of sending are not reordered when everyone sees the same order`() {
        val room = TwoSenders()
        room.receiveBob(CAROL)
        room.receiveAlice(CAROL)
        room.receiveBob(DAVE)
        room.receiveAlice(DAVE)
        assertEquals(0, room.ledger.stats().reordered)
    }

    @Test
    fun `two receivers seeing two senders in different orders are reordered`() {
        val room = TwoSenders()
        room.receiveAlice(CAROL)
        room.receiveBob(CAROL)
        room.receiveBob(DAVE)
        room.receiveAlice(DAVE)
        assertEquals(1, room.ledger.stats().reordered)
    }

    @Test
    fun `a private line from the one who wrote to the receiver that was not expected as text is early and no stray`() {
        ledger.recordPrivateWritten(ALICE, BOB)
        assertNull(ledger.recordReceived(BOB, ALICE, "titok", 1.seconds, isPrivate = true))
        val stats = ledger.stats()
        assertEquals(listOf(1L, 0L, 0L), listOf(stats.privateEarly, stats.privateExtra, stats.extra))
        assertTrue(stats.isClean)
    }

    @Test
    fun `a private line from someone who did not write to the receiver is a stray`() {
        ledger.recordPrivateWritten(ALICE, BOB)
        assertNull(ledger.recordReceived(CAROL, ALICE, "titok", 1.seconds, isPrivate = true))
        val stats = ledger.stats()
        assertEquals(listOf(0L, 1L, 1L), listOf(stats.privateEarly, stats.privateExtra, stats.extra))
    }

    @Test
    fun `a private line that was expected as text is delivered and not early`() {
        ledger.recordPrivateWritten(ALICE, BOB)
        ledger.recordSent(0, ALICE, "titok", 1000.milliseconds, setOf(BOB), isPrivate = true)
        assertEquals(3.milliseconds, ledger.recordReceived(BOB, ALICE, "titok", 1003.milliseconds, isPrivate = true))
        assertEquals(0, ledger.stats().privateEarly)
    }

    @Test
    fun `a receiver that missed a message does not make the others look reordered`() {
        val ledger = DeliveryLedger(users = 4)
        ledger.recordSent(0, ALICE, "one", 1000.milliseconds, setOf(CAROL))
        ledger.recordSent(1, BOB, "two", 1001.milliseconds, setOf(CAROL, DAVE))
        ledger.recordReceived(DAVE, BOB, "two", 1010.milliseconds) // DAVE joined between the two, and is read first
        ledger.recordReceived(CAROL, ALICE, "one", 1011.milliseconds)
        ledger.recordReceived(CAROL, BOB, "two", 1012.milliseconds)
        assertEquals(0, ledger.stats().reordered)
    }

    @Test
    fun `a private message arriving before room messages does not disturb the room's order`() {
        val ledger = DeliveryLedger(users = 4)
        ledger.recordSent(0, ALICE, "one", 1000.milliseconds, setOf(CAROL, DAVE))
        ledger.recordSent(1, ALICE, "two", 1001.milliseconds, setOf(CAROL, DAVE))
        ledger.recordSent(2, BOB, "hush", 1002.milliseconds, setOf(DAVE), isPrivate = true)
        ledger.recordReceived(CAROL, ALICE, "one", 1010.milliseconds)
        ledger.recordReceived(CAROL, ALICE, "two", 1011.milliseconds)
        ledger.recordReceived(DAVE, BOB, "hush", 1012.milliseconds, isPrivate = true)
        ledger.recordReceived(DAVE, ALICE, "one", 1013.milliseconds)
        ledger.recordReceived(DAVE, ALICE, "two", 1014.milliseconds)
        assertEquals(0, ledger.stats().reordered)
    }

    @Test
    fun `what was on its way to a receiver that left is counted apart and no fault`() {
        send(0)
        receive(CAROL, 0)
        ledger.recordLeft(BOB)
        val stats = ledger.stats()
        assertEquals(listOf(0L, 1L, 1L), listOf(stats.missing, stats.leftBeforeArrival, stats.delivered))
        assertTrue(stats.isClean)
        assertTrue(ledger.isSettled)
    }

    @Test
    fun `a message that arrives after its receiver was counted as gone is delivered after all`() {
        send(0)
        receive(CAROL, 0)
        ledger.recordLeft(BOB)
        assertEquals(1, ledger.stats().leftBeforeArrival)
        assertEquals(3.milliseconds, receive(BOB, 0))
        val stats = ledger.stats()
        assertEquals(listOf(0L, 0L, 2L, 0L), listOf(stats.leftBeforeArrival, stats.missing, stats.delivered, stats.duplicates))
        assertNull(receive(BOB, 0), "a second arrival is a duplicate")
        assertEquals(1, ledger.stats().duplicates)
    }

    @Test
    fun `the room's history shown to a bot that joined again is neither a duplicate nor new`() {
        send(0)
        receive(BOB, 0)
        receive(CAROL, 0)
        ledger.recordLeft(BOB)
        ledger.recordJoined(BOB)
        assertNull(receive(BOB, 0), "shown again as history")
        assertEquals(0, ledger.stats().duplicates)
        send(1)
        assertEquals(3.milliseconds, receive(BOB, 1), "what is said after it joined counts again")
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

    @Test
    fun `a note counts as delivered when its notice arrives`() {
        ledger.recordNoteSent(ALICE, BOB)
        assertFalse(ledger.isSettled)
        assertFalse(ledger.stats().isClean)

        assertTrue(ledger.recordNoteReceived(BOB, ALICE))

        assertTrue(ledger.isSettled)
        assertEquals(listOf(1L, 1L), ledger.stats().let { listOf(it.notesSent, it.notesDelivered) })
        assertTrue(ledger.stats().isClean)
    }

    @Test
    fun `a notice nobody expected is not a delivery`() {
        assertFalse(ledger.recordNoteReceived(BOB, ALICE))
        ledger.recordNoteSent(ALICE, BOB)
        assertFalse(ledger.recordNoteReceived(CAROL, ALICE), "another receiver")
        assertEquals(0, ledger.stats().notesDelivered)
    }

    @Test
    fun `two notes need two notices`() {
        ledger.recordNoteSent(ALICE, BOB)
        ledger.recordNoteSent(ALICE, BOB)
        ledger.recordNoteReceived(BOB, ALICE)
        assertFalse(ledger.isSettled)
        ledger.recordNoteReceived(BOB, ALICE)
        assertTrue(ledger.isSettled)
    }

    @Test
    fun `the history shown on coming back is neither a duplicate nor an extra`() {
        send(0)
        receive(BOB, 0)
        send(1, recipients = setOf(CAROL)) // sent while Bob was away

        ledger.recordBackInMain(BOB)
        assertNull(receive(BOB, 0), "a message he had got")
        assertNull(receive(BOB, 1), "a message he missed while away")

        val stats = ledger.stats()
        assertEquals(listOf(0L, 0L), listOf(stats.duplicates, stats.extra))
    }

    @Test
    fun `a message sent after coming back is counted as usual`() {
        send(0)
        ledger.recordBackInMain(BOB)
        send(1)

        assertEquals(3.milliseconds, receive(BOB, 1))
        assertEquals(1, ledger.stats().delivered)
    }
}
