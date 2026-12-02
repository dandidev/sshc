package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Presence

/**
 * The events that wait to be taken, for each presence in the order its first came; someone who is not in the chat,
 * as a person who is refused, has them too. Whoever takes them takes all at once. Reactor thread only.
 */
internal class Outbox {
    private var waiting = LinkedHashMap<Presence, MutableList<ChatEvent>>()

    /** Queues [event] for [presence]. */
    fun post(presence: Presence, event: ChatEvent) {
        waiting.getOrPut(presence) { mutableListOf() } += event
    }

    /** Returns every waiting event by presence, and empties the outbox. */
    fun takeAll(): Map<Presence, List<ChatEvent>> = waiting.also { waiting = LinkedHashMap() }

    /** Drops what waits for [presence], as someone gone is shown nothing more. */
    fun discard(presence: Presence) {
        waiting.remove(presence)
    }
}
