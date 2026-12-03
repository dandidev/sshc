package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Presence

/**
 * The house's one way to the [club], both ways: it sends the house's commands, and sorts what the club says into a
 * pigeonhole for each presence, where it waits until it is taken. Reactor thread only.
 */
internal class Mailroom(private val club: Club) {
    private var pigeonholes = LinkedHashMap<Presence, MutableList<ClubEvent>>()

    /** Sends [command] to the club, whose answer waits in the pigeonhole of the presence that sent it. */
    fun send(command: ClubCommand) {
        club.apply(command)
    }

    /** Returns what the club has said for [presence] since it was last taken, oldest first; what is for others stays. */
    fun takeFor(presence: Presence): List<ClubEvent> {
        fetch()
        return pigeonholes.remove(presence).orEmpty()
    }

    /** Returns everything the club has said since it was last taken, by presence, and empties every pigeonhole. */
    fun takeAll(): Map<Presence, List<ClubEvent>> {
        fetch()
        return pigeonholes.also { pigeonholes = LinkedHashMap() }
    }

    private fun fetch() {
        for ((presence, events) in club.takeEvents()) pigeonholes.getOrPut(presence) { mutableListOf() } += events
    }
}
