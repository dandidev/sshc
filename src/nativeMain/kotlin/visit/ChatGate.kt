package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Presence

/**
 * The program's one way to the [chat]: it hands each person a [ChatSeat], through which they send commands and take
 * their answers, and keeps the events no one has taken yet for the next round. Reactor thread only.
 */
internal class ChatGate(private val chat: Chat) {
    private val kept = LinkedHashMap<Presence, MutableList<ChatEvent>>()

    /** Returns the seat of [presence], through which that person, and only they, speak to the chat. */
    fun seatFor(presence: Presence): ChatSeat = ChatSeat(presence, chat::apply) { takeFor(presence) }

    /** Returns everything the chat has for anyone, by presence, and empties it. */
    fun takeAll(): Map<Presence, List<ChatEvent>> {
        keep()
        return LinkedHashMap(kept).also { kept.clear() }
    }

    // What the chat has for [presence] since it was last taken, oldest first; others' events stay.
    private fun takeFor(presence: Presence): List<ChatEvent> {
        keep()
        return kept.remove(presence).orEmpty()
    }

    private fun keep() {
        for ((presence, events) in chat.takeEvents()) kept.getOrPut(presence) { mutableListOf() } += events
    }
}
