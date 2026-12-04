package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.text.Text
import io.github.dandidev.sshc.visitlog.VisitLog

/**
 * Someone the [Doorman] let past the door, with all the reception needs of them, so that only the doorman reads the
 * client they came as: their connection [id], the [fingerprint] of their key, the [username] they gave, the [nick] it
 * is, and the [log] of their visit, which began at the door. The [Clubhouse] takes them on to the [Reception].
 */
internal data class Guest(
    val id: ClientId,
    val fingerprint: Fingerprint,
    val username: Text,
    val nick: Nick,
    val log: VisitLog,
) {
    /** The presence the connection stays as in the club. */
    val presence: Presence get() = id.presence()
}
