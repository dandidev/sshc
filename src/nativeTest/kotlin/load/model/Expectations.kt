package io.github.dandidev.sshc.load.model

import io.github.dandidev.sshc.load.DeliveryLedger
import io.github.dandidev.sshc.load.client.ClientEvent
import io.github.dandidev.sshc.load.isBackInMainNotice
import io.github.dandidev.sshc.load.isRefusalNotice
import io.github.dandidev.sshc.load.noteWriterOrNull
import io.github.dandidev.sshc.load.script.Destination
import io.github.dandidev.sshc.load.script.NOTE_LINE
import io.github.dandidev.sshc.load.script.OPENING_LINE
import io.github.dandidev.sshc.load.spokenLineOrNull
import kotlin.time.Duration

/**
 * What should arrive, from what the clients did and what they were shown: it turns each event of a client into
 * who is in which room, through the [Presence], and into what each of the others is to get, in the [ledger], and
 * each line a client was shown into what the ledger knows of it. A client that has gone to a private room, or whose
 * connection closed, is not expected to get what was on its way to it. A client that has asked to go back to the
 * main room is expected there again only when the server says it is back. Chat thread only.
 *
 * @param names the clients, in the order of the numbers the ledger knows them by.
 * @param nickOf returns the nick the server gave the client, which differs from its name if that was taken.
 */
internal class Expectations(
    private val names: List<String>,
    private val nickOf: (String) -> String?,
    private val ledger: DeliveryLedger,
    private val clock: () -> Duration,
) {
    private val presence = Presence()
    private val numbers = names.withIndex().associate { it.value to it.index }
    private val clientOfNick = mutableMapOf<String, String>()
    private val returning = mutableSetOf<String>() // asked to go back to the main room, and not yet told they are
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
            is ClientEvent.Left -> presence.left(client).forEach { ledger.recordBackInMain(number(it)) }.also { returning -= client }
            is ClientEvent.Closed -> {
                ledger.recordLeft(number(client))
                clientOfNick.values.remove(client)
            }
            is ClientEvent.Failed -> {}
        }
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
            if (returning.remove(client)) {
                presence.wentToMain(client)
                ledger.recordBackInMain(number(client))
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
