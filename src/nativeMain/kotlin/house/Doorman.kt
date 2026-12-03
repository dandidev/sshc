package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.command.nickOrNull
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.VisitLog

/**
 * The one who stands outside the house and looks at each client that got through the SSH login before it comes in.
 * Only what needs no one inside is looked at, the name: a name that is no nick is turned away at once. Whoever passes,
 * the doorman only lets past; where they go next is the [Clubhouse]'s. The log is told either way. Reactor thread only.
 */
internal class Doorman(private val server: SshServer) {
    /** Returns [client] as a guest if their name is a nick, or null: then they are told why not and closed. */
    fun admitOrNull(client: Client): Guest? {
        val fingerprint = Fingerprint(client.keyFingerprint, client.shortKeyFingerprint)
        val log = VisitLog(client.address, fingerprint)
        val nick = nickOrNull(client.username)
        if (nick == null) {
            log.refusedName(client.username)
            server.turnAway(client.id) { it.tell(LocalNotice.NickNotAllowed) }
            return null
        }
        return Guest(client.id, client.id.presence(), fingerprint, client.username, nick, log)
    }
}
