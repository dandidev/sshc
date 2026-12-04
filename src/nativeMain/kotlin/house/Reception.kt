package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog

// The club answers a join at once, with the welcome or the refusal first.
private const val JOIN_ANSWERED_FIRST = "a join is answered with a welcome or a refusal first"

/**
 * The front desk inside the house: it checks in the guests the [Doorman] lets past, asking the club through the
 * [mailroom] with a color picked by [pickColor], and gives each person it lets in their own [Butler], with their
 * [Badge] and their screen; it tells a butler when there is mail for them, and checks out the one that ends,
 * telling the club. Reactor thread only.
 */
internal class Reception(
    private val server: SshServer,
    private val mailroom: Mailroom,
    private val floodGuard: FloodGuard,
    private val pickColor: () -> NickColor,
) {
    private val butlers = linkedMapOf<Presence, Butler>()

    /**
     * Checks in [guest], whom the doorman let past: the club is asked, and the person gets a butler and a badge if it
     * lets them in, or is told why not and closed. The guest's log is told either way.
     */
    fun checkIn(guest: Guest) {
        val (id, fingerprint, username, nick, log) = guest
        val presence = guest.presence
        mailroom.send(ClubCommand.Join(presence, fingerprint, nick, pickColor()))
        val answer = mailroom.takeFor(presence)
        val first = answer.first() as? ClubEvent.Answer ?: error(JOIN_ANSWERED_FIRST)
        when (first) {
            is ClubEvent.Welcome -> {
                log.welcomed(first)
                val butler = butlerOf(id, log, Badge(presence, fingerprint, first.profile))
                butlers[presence] = butler
                butler.show(answer)
            }
            is ClubEvent.JoinRefused -> {
                log.refused(first.refusal, username)
                server.turnAway(id) { it.reply(answer) }
            }
            is ClubEvent.Renamed, is ClubEvent.NickRefused, is ClubEvent.ColorChanged -> error(JOIN_ANSWERED_FIRST)
        }
    }

    /** Passes [event] to the butler of its connection, if it has one still, and checks it out if that ends it. */
    fun handle(event: ConnectionEvent.FromClient) {
        val butler = butlers[event.clientId.presence()] ?: return
        butler.handle(event)?.let { checkOut(butler, it) }
    }

    /** Tells the butler of each person the club has said something for since; what is for no one is dropped. */
    fun deliver() {
        for (presence in mailroom.presencesWithMail()) {
            val butler = butlers[presence]
            if (butler != null) butler.bringNews() else mailroom.takeFor(presence)
        }
    }

    /** Checks out everyone, as the server stops. */
    fun shutDown() {
        // Over a copy, as each visit that ends is taken out.
        for (butler in butlers.values.toList()) checkOut(butler, LeaveReason.Shutdown)
    }

    // The person's butler, with their screen.
    private fun butlerOf(id: ClientId, log: VisitLog, badge: Badge): Butler {
        val screen = Screen(output = server.outputTo(id), profile = { badge.profile })
        return Butler(id, log, server, badge, screen, mailroom, floodGuard, pickColor)
    }

    private fun checkOut(butler: Butler, leaveReason: LeaveReason) {
        butler.end(leaveReason)
        mailroom.send(ClubCommand.LeaveClub(butler.presence))
        butlers.remove(butler.presence)
    }
}
