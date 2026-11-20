package io.github.dandidev.sshc.load

import kotlin.time.Duration

private const val NOTHING_RECEIVED = -1
private const val MAX_EXTRA_SAMPLES = 5

/** What the room's messages did, from the receivers' point of view. */
internal data class DeliveryStats(
    val sent: Long,
    val expected: Long,
    val delivered: Long,
    val missing: Long,
    val duplicates: Long,
    val reordered: Long,
    val extra: Long,
    val privateSent: Long = 0,
    val privateDelivered: Long = 0,
    val privateExtra: Long = 0,
    val privateEarly: Long = 0,
    val refused: Long = 0,
    val notesSent: Long = 0,
    val notesDelivered: Long = 0,
    val leftBeforeArrival: Long = 0,
) {
    /**
     * Whether every expected message and every note's notice arrived once, and the messages in order, and the
     * server refused none.
     */
    val isClean: Boolean
        get() = missing == 0L && duplicates == 0L && reordered == 0L && refused == 0L && notesDelivered == notesSent
}

/**
 * What one receiver missed: how many deliveries, between the sending times of the first and the last of those
 * messages, and whether it missed every message that was expected at it in between, which looks like a stretch
 * of time without hearing anything, not like single losses.
 */
internal data class ReceiverGap(
    val receiver: Int,
    val missing: Long,
    val firstSentAt: Duration,
    val lastSentAt: Duration,
    val isOneBlock: Boolean,
)

/** A line that nobody expected: who got it, from whom, what, in which room kind, and when. */
internal data class ExtraSample(val receiver: Int, val sender: Int, val text: String, val isPrivate: Boolean, val at: Duration)

/**
 * Who missed what at the end of a run, to look for what the missing deliveries have in common: the receivers
 * (most missing first), the senders, the texts, the minute of the run they were sent in, and how many messages no
 * expected receiver got, against how many only some did not.
 */
internal data class MissingBreakdown(
    val byReceiver: List<ReceiverGap>,
    val bySender: Map<Int, Long>,
    val byText: Map<String, Long>,
    val byMinute: Map<Int, Long>,
    val lostToAll: Int,
    val lostToSome: Int,
) {
    companion object {
        val NONE = MissingBreakdown(emptyList(), emptyMap(), emptyMap(), emptyMap(), 0, 0)
    }
}

/**
 * Keeps track of each message until everyone who should get it has got it.
 *
 * The messages carry no marker, so the chat reads like a real one: a received line is known by its
 * sender and its text, and stands for the newest message with both. A text comes back only after the
 * whole poem, minutes later, so an older message with the same text is long delivered or lost by then.
 * It keeps every message to the end, so that a late arrival is still known for what it is: about 400 messages
 * of 20 recipients in a default run, and at most the messages of a run times its users.
 */
internal class DeliveryLedger(users: Int) {
    private class SentMessage(
        val sender: Int,
        val text: String,
        val sentAt: Duration,
        val expected: Set<Int>,
        val outstanding: MutableSet<Int>,
        val isPrivate: Boolean,
    ) {
        /** The receivers that were counted as gone before it arrived; one that gets it after all is delivered. */
        val abandoned = mutableSetOf<Int>()

        /** Whether the server refused it for its message limit, so that nobody was to get it. */
        var isRefused = false
    }

    private val messages = mutableMapOf<Int, SentMessage>()
    private var outstanding = 0L
    private val newestSequence = mutableMapOf<Pair<Int, String>, Int>()
    private val newestOfSender = mutableMapOf<Int, Int>()
    private val lastRoomMessageReceived = IntArray(users) { NOTHING_RECEIVED }
    private val seenInOrder = mutableSetOf<Pair<Int, Int>>() // two room messages that some receiver got one right after the other
    private val lastSequenceReceived = mutableMapOf<Pair<Int, Int>, Int>() // by receiver and sender
    private var sent = 0L
    private var expected = 0L
    private var delivered = 0L
    private var duplicates = 0L
    private var leftBeforeArrival = 0L
    private var reordered = 0L
    private var extra = 0L
    private var privateSent = 0L
    private var privateDelivered = 0L
    private var privateExtra = 0L
    private var privateEarly = 0L
    private val privateWrittenTo = mutableSetOf<Pair<Int, Int>>() // by sender and target
    private var refused = 0L
    private val extraSamples = mutableListOf<ExtraSample>()
    private val duplicateSamples = mutableListOf<ExtraSample>()
    private var newestSent = -1
    // For each receiver, the messages before this sequence number are not new to it when they are shown again as the
    // history of a room it came back to.
    private val historyBefore = IntArray(users) { NOTHING_RECEIVED }
    private val notesOnTheWay = mutableMapOf<Pair<Int, Int>, Int>()
    private var notesSent = 0L
    private var notesDelivered = 0L

    /**
     * Notes that [sender] said [text] at [sentAt] as the room's message numbered [sequence], which each of
     * [recipients] should get. It was said in a private room if [isPrivate], and must arrive as such.
     */
    fun recordSent(sequence: Int, sender: Int, text: String, sentAt: Duration, recipients: Set<Int>, isPrivate: Boolean = false) {
        sent++
        newestSent = maxOf(newestSent, sequence)
        if (isPrivate) privateSent++
        expected += recipients.size
        newestSequence[sender to text] = sequence
        newestOfSender[sender] = sequence
        messages[sequence] = SentMessage(sender, text, sentAt, recipients, recipients.toMutableSet(), isPrivate)
        outstanding += recipients.size
    }

    /**
     * Notes that [receiver] got [text] from [sender] at [at], in a private room if [isPrivate]. Returns the
     * latency if this was an expected message arriving for the first time, in the room it was said in, and null
     * otherwise.
     */
    fun recordReceived(receiver: Int, sender: Int, text: String, at: Duration, isPrivate: Boolean = false): Duration? {
        val sequence = newestSequence[sender to text]
        if (isPrivate && (sender to receiver) in privateWrittenTo && !isExpectedPrivately(sequence, receiver)) {
            privateEarly++ // the other of the two got it before the model had it go into the room: no loss, and no leak
            return null
        }
        if (sequence != null && !isPrivate && sequence < historyBefore[receiver]) return null // shown again as history
        if (sequence == null) {
            noteExtra(receiver, sender, text, isPrivate, at)
            return null
        }
        val message = messages.getValue(sequence)
        if (message.isRefused) {
            noteExtra(receiver, sender, text, isPrivate, at) // the server said it wasn't sent
            return null
        }
        if (message.isPrivate != isPrivate) {
            noteExtra(receiver, sender, text, isPrivate, at, isPrivateExtra = true) // a private line shown as a main one, or the other way round, is no delivery
            return null
        }
        when {
            receiver in message.outstanding -> {
                message.outstanding -= receiver
                outstanding--
                delivered++
                if (isPrivate) privateDelivered++
                if (isReordered(receiver, message, sequence)) reordered++
                return at - message.sentAt
            }
            receiver in message.abandoned -> {
                message.abandoned -= receiver
                leftBeforeArrival--
                delivered++
                if (isPrivate) privateDelivered++
                return at - message.sentAt
            }
            receiver in message.expected -> {
                duplicates++
                if (duplicateSamples.size < MAX_EXTRA_SAMPLES) duplicateSamples += ExtraSample(receiver, sender, text, isPrivate, at)
            }
            else -> noteExtra(receiver, sender, text, isPrivate, at) // it joined while the message was on its way, or, if private, it was read by the wrong person
        }
        return null
    }

    private fun isExpectedPrivately(sequence: Int?, receiver: Int): Boolean {
        val message = sequence?.let(messages::get) ?: return false
        return message.isPrivate && receiver in message.expected
    }

    /** Notes that [sender] wrote privately to [target], so that a private line from [sender] reaching [target] is not a stray. */
    fun recordPrivateWritten(sender: Int, target: Int) {
        privateWrittenTo += sender to target
    }

    // The sending order of two senders is not up to the server, and no one but the server knows the order it chose.
    // What is not allowed is that two receivers see two room messages in opposite orders, which shows from each pair
    // that a receiver got one right after the other, or that one sender's messages, which share a connection, arrive
    // out of order. A receiver that missed a message, such as one that had just joined, says nothing about it. A private
    // message has no place in the room's order.
    private fun isReordered(receiver: Int, message: SentMessage, sequence: Int): Boolean {
        var isOutOfOrder = false
        if (!message.isPrivate) {
            val previous = lastRoomMessageReceived[receiver]
            if (previous != NOTHING_RECEIVED) {
                if ((sequence to previous) in seenInOrder) isOutOfOrder = true else seenInOrder += previous to sequence
            }
            lastRoomMessageReceived[receiver] = sequence
        }
        val senderKey = receiver to message.sender
        if (sequence < (lastSequenceReceived[senderKey] ?: NOTHING_RECEIVED)) isOutOfOrder = true else lastSequenceReceived[senderKey] = sequence
        return isOutOfOrder
    }

    // A line nobody expected; one of the two kinds of room is private if the line or the message it seems to be is.
    private fun noteExtra(receiver: Int, sender: Int, text: String, isPrivate: Boolean, at: Duration, isPrivateExtra: Boolean = isPrivate) {
        extra++
        if (isPrivateExtra) privateExtra++
        if (extraSamples.size < MAX_EXTRA_SAMPLES) extraSamples += ExtraSample(receiver, sender, text, isPrivate, at)
    }

    /**
     * Notes that [receiver] is back in the room, which shows it the room's last messages again: of the messages
     * sent so far, none counts as new to it any more, whether it got them before or missed them while away.
     */
    fun recordBackInMain(receiver: Int) {
        historyBefore[receiver] = newestSent + 1
    }

    /**
     * Notes that [receiver] has joined, which shows it the room's last messages: of the messages sent so far, none
     * counts as new to it, whether it got them on an earlier visit or missed them while away.
     */
    fun recordJoined(receiver: Int) {
        historyBefore[receiver] = newestSent + 1
    }

    /**
     * Notes that [receiver] is gone from the room the messages were said in, by leaving the chat or going to a private
     * room: what was still on its way to it is counted apart, as it left before it arrived, which is how the chat
     * works and no loss. One that arrives after all is counted as delivered then.
     */
    fun recordLeft(receiver: Int) {
        for (message in messages.values) {
            if (message.outstanding.remove(receiver)) {
                message.abandoned += receiver
                outstanding--
                leftBeforeArrival++
            }
        }
    }

    /** Notes that [sender] wrote privately to [target] without going on to talk, so that [target] is to get a notice. */
    fun recordNoteSent(sender: Int, target: Int) {
        notesSent++
        notesOnTheWay[sender to target] = (notesOnTheWay[sender to target] ?: 0) + 1
    }

    /** Notes that [receiver] got the notice of a private message from [writer]; returns false if none was expected. */
    fun recordNoteReceived(receiver: Int, writer: Int): Boolean {
        val key = writer to receiver
        val onTheWay = notesOnTheWay[key] ?: return false
        if (onTheWay == 1) notesOnTheWay -= key else notesOnTheWay[key] = onTheWay - 1
        notesDelivered++
        return true
    }

    /** The counts so far; what is still on its way counts as missing. */
    fun stats() = DeliveryStats(
        sent = sent,
        expected = expected,
        delivered = delivered,
        missing = outstanding,
        duplicates = duplicates,
        reordered = reordered,
        extra = extra,
        privateSent = privateSent,
        privateDelivered = privateDelivered,
        privateExtra = privateExtra,
        privateEarly = privateEarly,
        refused = refused,
        notesSent = notesSent,
        notesDelivered = notesDelivered,
        leftBeforeArrival = leftBeforeArrival,
    )

    /** Returns who missed what among the messages that have not arrived yet, for a run that has ended. */
    fun missingBreakdown(): MissingBreakdown {
        val lost = messages.values.filter { it.outstanding.isNotEmpty() }
        if (lost.isEmpty()) return MissingBreakdown.NONE
        val inOrder = messages.values.toList() // in the order they were sent: the sequence numbers only grow
        val gaps = lost.flatMap { it.outstanding }.toSet().map { receiver ->
            val missed = inOrder.filter { receiver in it.outstanding }
            val expectedBetween = inOrder.count { receiver in it.expected && it.sentAt in missed.first().sentAt..missed.last().sentAt }
            ReceiverGap(receiver, missed.size.toLong(), missed.first().sentAt, missed.last().sentAt, isOneBlock = expectedBetween == missed.size)
        }.sortedByDescending { it.missing }
        return MissingBreakdown(
            byReceiver = gaps,
            bySender = lost.groupingBy { it.sender }.fold(0L) { total, message -> total + message.outstanding.size },
            byText = lost.groupingBy { it.text }.fold(0L) { total, message -> total + message.outstanding.size },
            byMinute = lost.groupingBy { it.sentAt.inWholeMinutes.toInt() }.fold(0L) { total, message -> total + message.outstanding.size },
            lostToAll = lost.count { it.outstanding.size == it.expected.size },
            lostToSome = lost.count { it.outstanding.size < it.expected.size },
        )
    }

    /**
     * Notes that the server refused [sender]'s newest message for its message limit, so that nobody is to get it;
     * returns false if there is none, or it has reached someone already or been refused, since the notice then
     * is of something else, such as the line that opens a room.
     */
    fun recordRefused(sender: Int): Boolean {
        val message = newestOfSender[sender]?.let(messages::get) ?: return false
        if (message.isRefused || message.outstanding.size != message.expected.size) return false
        message.isRefused = true
        outstanding -= message.outstanding.size
        expected -= message.expected.size
        message.outstanding.clear()
        refused++
        return true
    }

    /** Returns the first few lines that came twice, to see what they were. */
    fun duplicateSamples(): List<ExtraSample> = duplicateSamples.toList()

    /** Returns the first few lines that nobody expected, to see what they were. */
    fun extraSamples(): List<ExtraSample> = extraSamples.toList()

    /** Whether nothing is on its way, so waiting for more would show nothing. */
    val isSettled: Boolean get() = outstanding == 0L && notesOnTheWay.isEmpty()
}
