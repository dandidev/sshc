package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshServer

// What the house does with a client's connection, whichever part of it does so.

private const val EXIT_STATUS_REFUSED = 1

/** Returns the presence in the club that the connection of [this] stays as. */
internal fun ClientId.presence(): Presence = Presence(number)

/** Returns what a screen of [client] writes to: the text goes out over this server. */
internal fun SshServer.outputTo(client: ClientId): (String) -> Unit = { send(client, it.encodeToByteArray()) }

/** Returns the fingerprint of the key [this] logged in with, with its short form. */
internal fun Client.fingerprint(): Fingerprint = Fingerprint(keyFingerprint, shortKeyFingerprint)

/** Tells [client], on a screen of its own that [tell] writes to, why it is not let in, and closes it with exit status 1. */
internal fun SshServer.turnAway(client: ClientId, tell: (Screen) -> Unit) {
    tell(Screen(outputTo(client)))
    closeNow(client, exitStatus = EXIT_STATUS_REFUSED)
}
