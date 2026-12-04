package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer

/**
 * One house of the [club] on this node, and the one that knows how its parts follow each other: a client that has
 * just connected meets the [Doorman] outside, whoever he lets past goes on to the [Reception], and everything else
 * that happens to a connection goes to the reception, which holds the visits. Under Raft every node has a house of
 * the same club. Reactor thread only.
 */
internal class Clubhouse(
    server: SshServer,
    club: Club,
    floodGuard: FloodGuard,
    pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    private val doorman = Doorman(server)
    private val reception = Reception(server, Mailroom(club), floodGuard, pickColor)

    /**
     * Passes [event] to the part of the house it is for. Everything comes over the one SSH server, so here it parts:
     * a client new to the house goes to the door, one the house already has to the reception.
     */
    fun handle(event: ConnectionEvent) {
        when (event) {
            is ConnectionEvent.Connected -> doorman.admitOrNull(event.client)?.let(reception::checkIn)
            is ConnectionEvent.FromClient -> reception.handle(event)
        }
    }

    /**
     * Passes [event], one of the last ones before the house closes, on as [handle] does, but for a line: the house
     * serves no lines any more. A client new to the house is still let in, to hear of the shutdown, and a connection
     * that ended ends as it did.
     */
    fun handleAtShutdown(event: ConnectionEvent) {
        if (event !is ConnectionEvent.Received) handle(event)
    }

    /** Has everyone inside brought what the club has said for them since. */
    fun deliver() = reception.deliver()

    /** Closes the house, as the server stops: everyone inside is checked out. */
    fun close() = reception.shutDown()
}
