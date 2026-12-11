package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import kotlin.time.Duration

/**
 * One house of the [club] on this node, which the club knows as the machine [node] in its run [run], and the one that knows how its parts follow each other: a client that has
 * just connected meets the [Doorman] outside, whoever he lets past goes on to the [Reception], and everything else
 * that happens to a connection goes to the reception, which holds the visits. Under Raft every node has a house of
 * the same club. Reactor thread only.
 */
internal class Clubhouse(
    server: SshServer,
    club: Club,
    floodGuard: FloodGuard,
    clock: () -> Duration,
    node: NodeId,
    run: Long,
    pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    private val doorman = Doorman(server)
    private val reception = Reception(server, Mailroom(club), floodGuard, pickColor, clock, node, run)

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

    /** Hands out what the club has said since, and sees to those who still wait to be let in. */
    fun deliver() {
        reception.deliver()
        reception.seeToWaiting()
    }

    /** Returns how long the house can be left alone if nothing happens, [Duration.INFINITE] without a limit. */
    fun timeUntilDue(): Duration = reception.timeUntilDue()

    /** Closes the house, as the server stops: everyone inside is checked out. */
    fun close() = reception.shutDown()

    /** Closes the house as the node is cut off from the club: everyone inside is told so and checked out. */
    fun giveUp() = reception.giveUp()
}
