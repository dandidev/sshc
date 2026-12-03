package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.Profile

/**
 * The badge the [Reception] gives a person it lets in, which they carry for the whole visit: what they send goes to the
 * club under their [presence], which no one else can give, only what is for them comes back, and it shows how they
 * look now, the [profile] the club last told them of. Reactor thread only.
 */
internal class Badge(
    /** The name of the person's stay in the club. */
    val presence: Presence,
    /** The fingerprint of the person's key, which their lines are counted by. */
    val fingerprint: Fingerprint,
    profile: Profile,
    private val apply: (ClubCommand) -> Unit,
    private val takeTheirs: () -> List<ClubEvent>,
) {
    /** How the person looks now, as the club has told them: the nick and color the prompt shows. */
    var profile: Profile = profile
        private set

    /** Sends the command that [command] makes of this badge's presence, such as `ClubCommand::LeaveClub`. */
    fun send(command: (Presence) -> ClubCommand) {
        apply(command(presence))
    }

    /** Returns what the club has had for this person since it was last taken, oldest first, noted on the badge. */
    fun takeAnswers(): List<ClubEvent> = takeTheirs().also(::note)

    /** Writes on the badge what the answers among [events] say of the person: a welcome, a new nick or a new color. */
    fun note(events: List<ClubEvent>) {
        for (answer in events.filterIsInstance<ClubEvent.Answer>()) {
            when (answer) {
                is ClubEvent.Welcome -> profile = answer.profile
                is ClubEvent.Renamed -> profile = answer.profile
                is ClubEvent.ColorChanged -> profile = answer.profile
                is ClubEvent.JoinRefused, is ClubEvent.NickRefused -> {} // the person looks as before
            }
        }
    }
}
