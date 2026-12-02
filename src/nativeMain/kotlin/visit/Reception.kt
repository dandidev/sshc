package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog

/**
 * The front desk, and the house's one way to the [club]: it checks in whom the [Doorman] lets in, asking the club with
 * a color picked by [pickColor], gives each person it lets in a [Visit] with a [Badge], passes each visit what is for
 * it, and checks out the one that ends. What the club says for no one yet it keeps until it is handed out. Reactor
 * thread only.
 */
internal class Reception(
    private val server: SshServer,
    private val club: Club,
    private val floodGuard: FloodGuard,
    private val pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    private val visits = linkedMapOf<Presence, Visit>()
    private val kept = LinkedHashMap<Presence, MutableList<ClubEvent>>()

    /**
     * Checks in [client], whom the doorman let in as [nick]: the club is asked, and the person gets a visit and a badge
     * if it lets them in, or is told why not and closed. The [log] is told either way.
     */
    fun checkIn(client: Client, nick: Nick, log: VisitLog) {
        val presence = client.id.presence()
        val fingerprint = client.fingerprint()
        club.apply(ClubCommand.Join(presence, fingerprint, nick, pickColor()))
        val answer = takeFor(presence)
        when (val first = answer.first()) { // the club answers a join with the welcome or the refusal first
            is ClubEvent.Welcome -> {
                log.welcomed(first)
                val visit = Visit(client.id, fingerprint, first.profile, log, server, badgeFor(presence), floodGuard, pickColor)
                visits[presence] = visit
                visit.show(answer)
            }
            is ClubEvent.JoinRefused -> {
                log.refused(first.refusal, client.username)
                server.turnAway(client.id) { it.reply(answer) }
            }
            else -> error("a join is answered with a welcome or a refusal first")
        }
    }

    /** Passes [event] to the visit of its connection, if it has one still, and checks it out if that ends it. */
    fun handle(event: ConnectionEvent) {
        val visit = visits[event.clientId.presence()] ?: return
        visit.handle(event)?.let { checkOut(visit, it) }
    }

    /** Hands each person who has a visit what the club has said for them since; what is for no one is dropped. */
    fun deliver() {
        keep()
        for ((presence, theirs) in kept) visits[presence]?.show(theirs)
        kept.clear()
    }

    /** Checks out every visit, as the server stops. */
    fun shutDown() {
        // Over a copy, as each visit that ends is taken out.
        for (visit in visits.values.toList()) checkOut(visit, LeaveReason.Shutdown)
    }

    private fun badgeFor(presence: Presence) = Badge(presence, club::apply) { takeFor(presence) }

    private fun checkOut(visit: Visit, leaveReason: LeaveReason) {
        visit.end(leaveReason)
        visits.remove(visit.presence)
    }

    // What the club has for [presence] since it was last taken, oldest first; others' events stay.
    private fun takeFor(presence: Presence): List<ClubEvent> {
        keep()
        return kept.remove(presence).orEmpty()
    }

    private fun keep() {
        for ((presence, events) in club.takeEvents()) kept.getOrPut(presence) { mutableListOf() } += events
    }
}
