package io.github.dandidev.sshc.load.model

import io.github.dandidev.sshc.load.DeliveryLedger
import io.github.dandidev.sshc.load.client.ClientEvent
import io.github.dandidev.sshc.load.client.LeaveCause
import io.github.dandidev.sshc.load.enteredPrivateRoomWithOrNull
import io.github.dandidev.sshc.load.isBackInMainNotice
import io.github.dandidev.sshc.load.isRefusalNotice
import io.github.dandidev.sshc.load.noteWriterOrNull
import io.github.dandidev.sshc.load.script.Destination
import io.github.dandidev.sshc.load.script.NOTE_LINE
import io.github.dandidev.sshc.load.script.OPENING_LINE
import io.github.dandidev.sshc.load.spokenLineOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

// The model lets a lost user leave this much before the server does, so that the history the server shows the one in its
// room is never read before the model has it back in the main room.
private val DEPARTURE_EARLY = 200.milliseconds

/**
 * What should arrive, from what the clients did and what they were shown: it turns each event of a client into
 * who is in which room, through the [Presence], and into what each of the others is to get, in the [ledger], and
 * each line a client was shown into what the ledger knows of it. A client that has gone to a private room, or whose
 * connection closed, is not expected to get what was on its way to it. A client that has asked to go back to the
 * main room is expected there again only when the server says it is back. Chat thread only.
 *
 * @param names the clients, in the order of the numbers the ledger knows them by.
 * @param nickOf returns the nick the server gave the client, which differs from its name if that was taken.
 * @param lostGrace how long the server keeps a user whose connection was lost: until it is over, the user is in the
 * chat and its rooms are open, and the one in a room with it is not back in the main room.
 */
internal class Expectations(
    private val names: List<String>,
    private val nickOf: (String) -> String?,
    private val ledger: DeliveryLedger,
    private val clock: () -> Duration,
    private val lostGrace: Duration = Duration.ZERO,
) {
    private val presence = Presence()
    private val numbers = names.withIndex().associate { it.value to it.index }
    private val clientOfNick = mutableMapOf<String, String>()
    private val lostClients = mutableSetOf<String>() // connection gone, user still in the chat for the grace
    private val returning = mutableSetOf<String>() // asked to go back to the main room, and not yet told they are
    private val departures = ArrayDeque<Pair<Duration, String>>() // in the order they fall due, as the grace is the same for all
    private var sequence = 0

    /** How many messages were said so far, in the room or privately; notes and the lines that open a room are not. */
    val messageCount: Int get() = sequence

    /** How many private rooms are open. */
    val openRoomCount: Int get() = presence.privateRoomCount

    /** Notes that the login of [client] is done, before its welcome, which brings the room's last lines. */
    fun loggedIn(client: String) = ledger.recordJoined(number(client))

    /** Takes in what a client did. */
    fun onEvent(event: ClientEvent) {
        val client = event.client
        when (event) {
            is ClientEvent.Joined -> {
                presence.joined(client)
                nickOf(client)?.let { clientOfNick[it] = client }
            }
            is ClientEvent.Said -> (presence.said(client) as? Said.Heard)?.let { heard -> expectLine(client, event.text, heard) }
            is ClientEvent.SaidPrivately -> saidPrivately(event)
            is ClientEvent.WentTo -> wentTo(event)
            is ClientEvent.Left -> {
                returning -= client
                if (event.cause == LeaveCause.QUIT || lostGrace.isPositive().not()) leaveChat(client) else lose(client)
            }
            is ClientEvent.Closed -> {
                ledger.recordLeft(number(client))
                if (client !in lostClients) clientOfNick.values.remove(client) // a lost one can still be written to
            }
            is ClientEvent.Failed -> {}
        }
    }

    /** Lets the users whose grace is over leave the chat, at [now]. */
    fun advance(now: Duration) {
        while (departures.isNotEmpty() && departures.first().first <= now) leaveChat(departures.removeFirst().second)
    }

    /**
     * Takes in a [line] the server showed [client], and returns the latency if it was a line that was expected there
     * and has arrived for the first time, or null otherwise.
     */
    fun onLine(client: String, line: String): Duration? {
        if (isRefusalNotice(line)) {
            ledger.recordRefused(number(client))
            return null
        }
        if (isBackInMainNotice(line)) {
            val wasReturning = returning.remove(client)
            if (wasReturning || presence.roomOf(client) is Room.Private) { // asked to, or the room closed under it
                presence.wentToMain(client)
                ledger.recordBackInMain(number(client))
            }
            return null
        }
        enteredPrivateRoomWithOrNull(line)?.let { nick ->
            val other = clientOfNick[nick] ?: names.firstOrNull { it == nick } ?: return null
            if (presence.roomOf(client) != Room.Private(other)) { // the server took it in where the model thought it refused
                if (presence.roomOf(client) == Room.Main) ledger.recordLeft(number(client))
                presence.enteredPrivate(client, other)
            }
            return null
        }
        noteWriterOrNull(line)?.let { nick ->
            clientOfNick[nick]?.let { ledger.recordNoteReceived(number(client), number(it)) }
            return null
        }
        val spoken = spokenLineOrNull(line) ?: return null
        if (spoken.text == OPENING_LINE || spoken.text == NOTE_LINE) return null
        val sender = clientOfNick[spoken.nick] ?: return null // a person
        return ledger.recordReceived(number(client), number(sender), spoken.text, clock(), spoken.isPrivate)
    }

    private fun lose(client: String) {
        presence.lost(client)
        lostClients += client
        departures += clock() + lostGrace - DEPARTURE_EARLY to client
    }

    private fun leaveChat(client: String) {
        lostClients -= client
        clientOfNick.values.remove(client)
        presence.left(client).forEach { ledger.recordBackInMain(number(it)) }
    }

    private fun saidPrivately(event: ClientEvent.SaidPrivately) {
        val target = clientOfNick[event.nick] ?: return
        val client = event.client
        val wasInMain = presence.roomOf(client) == Room.Main
        val heard = presence.saidPrivately(client, target) as? Said.Heard ?: return
        ledger.recordPrivateWritten(number(client), number(target))
        if (wasInMain) ledger.recordLeft(number(client))
        when (event.text) {
            OPENING_LINE -> {}
            NOTE_LINE -> if (target in heard.noticeTo) ledger.recordNoteSent(number(client), number(target))
            else -> if (heard.textTo.isNotEmpty()) expectLine(client, event.text, heard)
        }
    }

    private fun wentTo(event: ClientEvent.WentTo) {
        val client = event.client
        when (val destination = event.destination) {
            Destination.Main -> returning += client
            is Destination.Private -> {
                val target = clientOfNick[destination.nick] ?: return
                val wasInMain = presence.roomOf(client) == Room.Main
                if (presence.wentToPrivate(client, target) && wasInMain) ledger.recordLeft(number(client))
            }
        }
    }

    private fun expectLine(client: String, text: String, heard: Said.Heard) {
        val recipients = heard.textTo.mapTo(mutableSetOf(), ::number)
        ledger.recordSent(sequence++, number(client), text, clock(), recipients, isPrivate = heard.room is Room.Private)
    }

    private fun number(client: String): Int = numbers.getValue(client)
}
