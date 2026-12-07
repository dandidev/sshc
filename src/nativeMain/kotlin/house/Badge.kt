package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.Profile

/**
 * The badge the [Reception] gives a person it lets in, which they wear for the whole visit: it shows who they are, the
 * [presence] their stay in the club goes by, and how they look now, the [profile] the club last told them of. It
 * carries nothing to the club. Reactor thread only.
 */
internal class Badge(
    /** The name of the person's stay in the club, which what they send goes under. */
    val presence: Presence,
    /** The fingerprint of the person's key, which their lines are counted by. */
    val fingerprint: Fingerprint,
    profile: Profile,
) {
    /** How the person looks now, as the club has told them: the nick and color the prompt shows. */
    var profile: Profile = profile
        private set

    /** Whether the club has let the person go without their asking, as their machine was taken for gone. */
    var isRemoved: Boolean = false
        private set

    /**
     * Writes on the badge what [events] say of the person: a welcome, a new nick or a new color among the answers, and
     * whether they were removed.
     */
    fun note(events: List<ClubEvent>) {
        if (ClubEvent.Removed in events) isRemoved = true
        for (answer in events.filterIsInstance<ClubEvent.Answer>()) {
            when (answer) {
                is ClubEvent.Welcome -> profile = answer.profile
                is ClubEvent.Renamed -> profile = answer.profile
                is ClubEvent.ColorChanged -> profile = answer.profile
                is ClubEvent.JoinRefused, is ClubEvent.NickRefused, ClubEvent.MessageSaid -> {} // the person looks as before
            }
        }
    }
}
