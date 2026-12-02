package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Presence

/**
 * The one that takes the events of the [chat], so that each person can take theirs when they need them, the answer to a
 * line before the prompt for one, and the rest are kept for the next round. Reactor thread only.
 */
internal class ChatEvents(private val chat: Chat) {
    private val kept = LinkedHashMap<Presence, MutableList<ChatEvent>>()

    /** Returns what the chat has for [presence] since it was last taken, oldest first; others' events stay. */
    fun takeFor(presence: Presence): List<ChatEvent> {
        keep()
        return kept.remove(presence).orEmpty()
    }

    /** Returns everything the chat has for anyone, by presence, and empties it. */
    fun takeAll(): Map<Presence, List<ChatEvent>> {
        keep()
        return LinkedHashMap(kept).also { kept.clear() }
    }

    private fun keep() {
        for ((presence, events) in chat.takeEvents()) kept.getOrPut(presence) { mutableListOf() } += events
    }
}
