package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.chat.Profile

/**
 * A person in the chat, with the events they haven't seen yet. It decides nothing: the chat does. [onEvents]
 * runs when the first event waits, so whoever shows them is told once however many follow.
 */
internal class User(
    /** The name of the person's stay, which the events of the user are addressed to. */
    val presence: Presence,
    /** The fingerprint of the key that identifies the person. */
    val fingerprint: Fingerprint,
    profile: Profile,
    private val onEvents: (User) -> Unit,
) {
    private val events = ArrayDeque<ChatEvent>()

    /** The nick and color, as the others see them now. */
    var profile: Profile = profile

    /** Returns the events not seen yet, oldest first, and empties the queue. */
    fun takeEvents(): List<ChatEvent> = events.toList().also { events.clear() }

    /** Queues [event] until the person is shown it. */
    fun post(event: ChatEvent) {
        val wasEmpty = events.isEmpty()
        events.addLast(event)
        if (wasEmpty) onEvents(this)
    }
}
