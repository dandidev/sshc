package io.github.dandidev.sshc.load.model

import io.github.dandidev.sshc.load.DeliveryLedger
import io.github.dandidev.sshc.load.client.ClientEvent
import io.github.dandidev.sshc.load.isRefusalNotice
import io.github.dandidev.sshc.load.spokenLineOrNull
import kotlin.time.Duration

/**
 * What should arrive, from what the clients did and what they were shown: it turns each event of a client into
 * who is in the chat, through the [Presence], and into what each of the others is to get, in the [ledger], and each
 * line a client was shown into what the ledger knows of it. A client whose connection closed is not expected to get
 * what was on its way to it. Chat thread only.
 *
 * @param names the clients, in the order of the numbers the ledger knows them by.
 * @param nickOf returns the nick the server gave the client, which differs from its name if that was taken.
 */
internal class Expectations(
    names: List<String>,
    private val nickOf: (String) -> String?,
    private val ledger: DeliveryLedger,
    private val clock: () -> Duration,
) {
    private val presence = Presence()
    private val numbers = names.withIndex().associate { it.value to it.index }
    private val clientOfNick = mutableMapOf<String, String>()
    private var sequence = 0

    /** How many messages were said so far. */
    val messageCount: Int get() = sequence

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
            is ClientEvent.Said -> presence.hearersOf(client)?.let { expectLine(client, event.text, it) }
            is ClientEvent.Left -> leaveChat(client)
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
        val spoken = spokenLineOrNull(line) ?: return null
        val sender = clientOfNick[spoken.nick] ?: return null // a person
        return ledger.recordReceived(number(client), number(sender), spoken.text, clock())
    }

    private fun leaveChat(client: String) {
        clientOfNick.values.remove(client)
        presence.left(client)
    }

    private fun expectLine(client: String, text: String, hearers: Set<String>) {
        val recipients = hearers.mapTo(mutableSetOf(), ::number)
        ledger.recordSent(sequence++, number(client), text, clock(), recipients)
    }

    private fun number(client: String): Int = numbers.getValue(client)
}
