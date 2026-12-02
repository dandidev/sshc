package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Presence

/**
 * The badge the [Reception] gives a person it lets in, which they carry for the whole visit: what they send goes to the
 * club under their [presence], which no one else can give, and only what is for them comes back. Reactor thread only.
 */
internal class Badge(
    /** The name of the person's stay in the club. */
    val presence: Presence,
    private val apply: (ClubCommand) -> Unit,
    private val takeTheirs: () -> List<ClubEvent>,
) {
    /** Sends the command that [command] makes of this badge's presence, such as `ClubCommand::LeaveClub`. */
    fun send(command: (Presence) -> ClubCommand) {
        apply(command(presence))
    }

    /** Returns what the club has had for this person since it was last taken, oldest first. */
    fun takeAnswers(): List<ClubEvent> = takeTheirs()
}
