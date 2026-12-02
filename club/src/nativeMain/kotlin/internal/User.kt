package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.Profile

/**
 * A person in the club. It decides nothing: the club does. What is for them goes to the [outbox] under their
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
    fun post(event: ClubEvent) {
        outbox.post(presence, event)
    }
}
