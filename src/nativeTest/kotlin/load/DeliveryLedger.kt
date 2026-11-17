package io.github.dandidev.sshc.load

import kotlin.time.Duration

private const val NOTHING_RECEIVED = -1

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
) {
    /** Whether every expected message arrived once, and in order. */
    val isClean: Boolean get() = missing == 0L && duplicates == 0L && reordered == 0L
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
    private class SentMessage(val sentAt: Duration, val expected: Set<Int>, val outstanding: MutableSet<Int>, val isPrivate: Boolean)

    private val messages = mutableMapOf<Int, SentMessage>()
    private var outstanding = 0L
    private val newestSequence = mutableMapOf<Pair<Int, String>, Int>()
    private val lastReceived = IntArray(users) { NOTHING_RECEIVED }
    private var sent = 0L
    private var expected = 0L
    private var delivered = 0L
    private var duplicates = 0L
    private var reordered = 0L
    private var extra = 0L
    private var privateSent = 0L
    private var privateDelivered = 0L
    private var privateExtra = 0L

    /**
     * Notes that [sender] said [text] at [sentAt] as the room's message numbered [sequence], which each of
     * [recipients] should get. It was said in a private room if [isPrivate], and must arrive as such.
     */
    fun recordSent(sequence: Int, sender: Int, text: String, sentAt: Duration, recipients: Set<Int>, isPrivate: Boolean = false) {
        sent++
        if (isPrivate) privateSent++
        expected += recipients.size
        newestSequence[sender to text] = sequence
        messages[sequence] = SentMessage(sentAt, recipients, recipients.toMutableSet(), isPrivate)
        outstanding += recipients.size
    }

    /**
     * Notes that [receiver] got [text] from [sender] at [at], in a private room if [isPrivate]. Returns the
     * latency if this was an expected message arriving for the first time, in the room it was said in, and null
     * otherwise.
     */
    fun recordReceived(receiver: Int, sender: Int, text: String, at: Duration, isPrivate: Boolean = false): Duration? {
        val sequence = newestSequence[sender to text]
        if (sequence == null) {
            extra++
            if (isPrivate) privateExtra++
            return null
        }
        val message = messages.getValue(sequence)
        if (message.isPrivate != isPrivate) {
            extra++ // a private line shown as a main one, or the other way round, is no delivery
            privateExtra++
            return null
        }
        when {
            receiver in message.outstanding -> {
                message.outstanding -= receiver
                outstanding--
                delivered++
                if (isPrivate) privateDelivered++
                if (sequence < lastReceived[receiver]) reordered++ else lastReceived[receiver] = sequence
                return at - message.sentAt
            }
            receiver in message.expected -> duplicates++
            else -> {
                extra++ // it joined while the message was on its way, or, if private, it was read by the wrong person
                if (isPrivate) privateExtra++
            }
        }
        return null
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
    )

    /** Whether nothing is on its way, so waiting for more would show nothing. */
    val isSettled: Boolean get() = outstanding == 0L
}
