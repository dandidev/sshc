package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.DropReason
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog
import kotlin.time.Duration

// The club answers a join with the welcome or the refusal first.
private const val JOIN_ANSWERED_FIRST = "a join is answered with a welcome or a refusal first"

/**
 * The front desk inside the house: it checks in the guests the [Doorman] lets past, asking the club through the
 * [mailroom] with a color picked by [pickColor], and gives each person it lets in their own [Butler], with their
 * [Badge] and their screen; it tells a butler when there is mail for them, and checks out the one that ends,
 * telling the club. A guest whose join the club hasn't answered yet waits in the [waitingRoom]. Everyone it checks in
 * is in the club on the machine [node], in its run [run], and the lines that [clock] times for them are timed too: if
 * one goes unanswered too long, it gives up on the club and checks out everyone. Reactor thread only.
 */
internal class Reception(
    private val server: SshServer,
    private val mailroom: Mailroom,
    private val floodGuard: FloodGuard,
    private val pickColor: () -> NickColor,
    private val clock: () -> Duration,
    private val node: NodeId,
    private val run: Long,
) {
    private val butlers = linkedMapOf<Presence, Butler>()
    private val waitingRoom = WaitingRoom(server, mailroom, clock)

    /**
     * Checks in [guest], whom the doorman let past: the club is asked, and the person gets a butler and a badge if it
     * lets them in, or is told why not and closed. If it doesn't answer at once, they wait. The guest's log is told
     * what became of it.
     */
    fun checkIn(guest: Guest) {
        val presence = guest.id.presence(node, run)
        mailroom.send(ClubCommand.Join(presence, guest.fingerprint, guest.nick, pickColor()))
        val answer = mailroom.takeFor(presence)
        if (answer.isEmpty()) waitingRoom.wait(presence, guest) else admit(guest, presence, answer)
    }

    /** Passes [event] to the butler of its connection, if it has one still, and checks it out if that ends it. */
    fun handle(event: ConnectionEvent.FromClient) {
        val presence = event.clientId.presence(node, run)
        if (waitingRoom.tryHandle(presence, event)) return
        val butler = butlers[presence] ?: return
        butler.handle(event)?.let { checkOut(butler, it) }
    }

    /**
     * Tells the butler of each person the club has said something for since, and checks out those it removed; what is
     * for no one is dropped.
     */
    fun deliver() {
        for (presence in mailroom.presencesWithMail()) {
            val butler = butlers[presence]
            val waiting = waitingRoom.takeOrNull(presence)
            when {
                butler != null -> butler.bringNews()
                waiting != null -> admit(waiting, presence, mailroom.takeFor(presence))
                else -> mailroom.takeFor(presence)
            }
            butlers[presence]?.takeIf { it.isRemoved }?.let { checkOut(it, LeaveReason.Dropped(DropReason.NODE_LOST)) }
        }
    }

    /**
     * Tells those who have waited long enough, for their join or for a line, that they are waiting, gives up the joins
     * that took too long, and checks out everyone if a line did.
     */
    fun seeToWaiting() {
        if (butlers.values.any { it.waitingLines.isOverdue }) {
            checkOutAll(LeaveReason.Dropped(DropReason.NO_ANSWER))
        } else {
            butlers.values.forEach { it.tellWaiting() }
        }
        waitingRoom.seeToWaiting()
    }

    /** Returns how long it is until [seeToWaiting] has something to do, or [Duration.INFINITE] if nothing waits. */
    fun timeUntilDue(): Duration {
        val due = (listOfNotNull(waitingRoom.dueAt()) + butlers.values.mapNotNull { it.waitingLines.dueAt() }).minOrNull()
        return due?.let { (it - clock()).coerceAtLeast(Duration.ZERO) } ?: Duration.INFINITE
    }

    /** Checks out everyone, and tells those who still wait, as the server stops. */
    fun shutDown() {
        waitingRoom.shutDown()
        checkOutAll(LeaveReason.Shutdown)
    }

    /** Checks out everyone, telling them the club is lost, and tells those who still wait, as the node is cut off. */
    fun giveUp() {
        waitingRoom.shutDown()
        checkOutAll(LeaveReason.Dropped(DropReason.NODE_LOST))
    }

    private fun checkOutAll(leaveReason: LeaveReason) {
        // Over a copy, as each visit that ends is taken out.
        for (butler in butlers.values.toList()) checkOut(butler, leaveReason)
    }

    private fun admit(guest: Guest, presence: Presence, answer: List<ClubEvent>) {
        val first = answer.first() as? ClubEvent.Answer ?: error(JOIN_ANSWERED_FIRST)
        when (first) {
            is ClubEvent.Welcome -> {
                guest.log.welcomed(first)
                val butler = butlerOf(guest.id, guest.log, Badge(presence, guest.fingerprint, first.profile))
                butlers[presence] = butler
                butler.show(answer)
            }
            is ClubEvent.JoinRefused -> {
                guest.log.refused(first.refusal, guest.username)
                server.turnAway(guest.id) { it.reply(answer) }
            }
            is ClubEvent.Renamed, is ClubEvent.NickRefused, is ClubEvent.ColorChanged, ClubEvent.MessageSaid -> error(JOIN_ANSWERED_FIRST)
        }
    }

    // The person's butler, with their screen.
    private fun butlerOf(id: ClientId, log: VisitLog, badge: Badge): Butler {
        val screen = Screen(output = server.outputTo(id), profile = { badge.profile })
        return Butler(id, log, server, badge, screen, mailroom, floodGuard, pickColor, WaitingLines(clock))
    }

    // Someone the club removed is out of it already, so it isn't told.
    private fun checkOut(butler: Butler, leaveReason: LeaveReason) {
        butler.end(leaveReason)
        if (!butler.isRemoved) mailroom.send(ClubCommand.LeaveClub(butler.presence))
        butlers.remove(butler.presence)
    }
}
