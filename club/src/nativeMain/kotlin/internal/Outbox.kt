package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Presence

/**
 * The events that wait to be taken, for each presence in the order its first came; someone who is not in the club,
 * as a person who is refused, has them too. Whoever takes them takes all at once. Reactor thread only.
 */
internal class Outbox {
    private var waiting = LinkedHashMap<Presence, MutableList<ClubEvent>>()

    /** Queues [event] for [presence]. */
    fun post(presence: Presence, event: ClubEvent) {
        waiting.getOrPut(presence) { mutableListOf() } += event
    }

    /** Returns every waiting event by presence, and empties the outbox. */
    fun takeAll(): Map<Presence, List<ClubEvent>> = waiting.also { waiting = LinkedHashMap() }

    /** Drops what waits for [presence], as someone gone is shown nothing more. */
    fun discard(presence: Presence) {
        waiting.remove(presence)
    }
}
