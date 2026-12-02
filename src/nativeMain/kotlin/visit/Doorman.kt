package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.command.nickOrNull
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.VisitLog

/**
 * The one at the door, asked for each client that has logged in whether it comes in. Only the name is looked at here,
 * as that needs no one else: a name that is no nick is turned away at once, and anyone else is handed to the
 * [reception] to be checked in. The log is told either way. Reactor thread only.
 */
internal class Doorman(
    private val server: SshServer,
    private val reception: Reception,
) {
    /** Lets [client] in to the reception if their name is a nick, or tells them why not and closes them. */
    fun admit(client: Client) {
        val log = VisitLog(client.address, client.fingerprint())
        val nick = nickOrNull(client.username)
        if (nick == null) {
            log.refusedName(client.username)
            server.turnAway(client.id) { it.tell(LocalNotice.NickNotAllowed) }
            return
        }
        reception.checkIn(client, nick, log)
    }
}
