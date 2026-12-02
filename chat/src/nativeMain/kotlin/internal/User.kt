package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.chat.Profile

/**
 * A person in the chat. It decides nothing: the chat does. What is for them goes to the [outbox] under their
 * [presence].
 */
internal class User(
    /** The name of the person's stay, which the events of the user are addressed to. */
    val presence: Presence,
    /** The fingerprint of the key that identifies the person. */
    val fingerprint: Fingerprint,
    profile: Profile,
    private val outbox: Outbox,
) {
    /** The nick and color, as the others see them now. */
    var profile: Profile = profile

    /** Queues [event] for the person. */
    fun post(event: ChatEvent) {
        outbox.post(presence, event)
    }
}
