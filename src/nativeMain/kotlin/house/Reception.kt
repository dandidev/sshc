package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.DropReason
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// The club answers a join with the welcome or the refusal first.
private const val JOIN_ANSWERED_FIRST = "a join is answered with a welcome or a refusal first"

// How long a join may go unanswered before the person is told, and before the reception gives it up.
internal val WAITING_TOLD_AFTER = 300.milliseconds
internal val JOIN_GIVEN_UP_AFTER = 10.seconds

// How long a line may go unanswered before the reception gives up on the club; it is told after WAITING_TOLD_AFTER.
internal val LINE_GIVEN_UP_AFTER = 10.seconds

/**
 * The front desk inside the house: it checks in the guests the [Doorman] lets past, asking the club through the
 * [mailroom] with a color picked by [pickColor], and gives each person it lets in their own [Butler], with their
 * [Badge] and their screen; it tells a butler when there is mail for them, and checks out the one that ends,
 * telling the club. A guest whose join the club hasn't
 * answered yet waits as a [PendingGuest], timed by [clock]. Everyone it checks in is in the club under [node].
 * If a line goes
 * unanswered too long, it gives up on the club and checks out everyone. Reactor thread only.
 */
internal class Reception(
    private val server: SshServer,
    private val mailroom: Mailroom,
    private val floodGuard: FloodGuard,
    private val pickColor: () -> NickColor,
    private val clock: () -> Duration,
    private val node: Long,
) {
    private val butlers = linkedMapOf<Presence, Butler>()

    // No more of them than connections, so they need no limit of their own.
    private val pending = linkedMapOf<Presence, PendingGuest>()

    /**
     * Checks in [guest], whom the doorman let past: the club is asked, and the person gets a butler and a badge if it
     * lets them in, or is told why not and closed. If it doesn't answer at once, they wait. The guest's log is told
     * what became of it.
     */
    fun checkIn(guest: Guest) {
        val presence = guest.id.presence(node)
        mailroom.send(ClubCommand.Join(presence, guest.fingerprint, guest.nick, pickColor()))
        val answer = mailroom.takeFor(presence)
        if (answer.isEmpty()) pending[presence] = PendingGuest(guest, clock()) else admit(guest, answer)
    }

    /** Passes [event] to the butler of its connection, if it has one still, and checks it out if that ends it. */
    fun handle(event: ConnectionEvent.FromClient) {
        val presence = event.clientId.presence(node)
        pending[presence]?.let { return handleWaiting(it.guest, event) }
        val butler = butlers[presence] ?: return
        butler.handle(event)?.let { checkOut(butler, it) }
    }

    /** Tells the butler of each person the club has said something for since; what is for no one is dropped. */
    fun deliver() {
        for (presence in mailroom.presencesWithMail()) {
            val butler = butlers[presence]
            val waiting = pending.remove(presence)
            when {
                butler != null -> butler.bringNews()
                waiting != null -> admit(waiting.guest, mailroom.takeFor(presence))
                else -> mailroom.takeFor(presence)
            }
        }
    }

    /**
     * Tells those who have waited long enough, for their join or for a line, that they are waiting, gives up the joins
     * that took too long, and checks out everyone if a line did.
     */
    fun seeToWaiting() {
        if (butlers.values.any { it.isLineOverdue }) {
            checkOutAll(LeaveReason.Dropped(DropReason.NO_ANSWER))
        } else {
            butlers.values.forEach { it.tellWaiting() }
        }
        val now = clock()
        // Over a copy, as each join that is given up is taken out.
        for (waiting in pending.values.toList()) {
            val waited = now - waiting.since
            val guest = waiting.guest
            if (waited >= JOIN_GIVEN_UP_AFTER) {
                guest.log.joinTimedOut(guest.username)
                withdraw(guest)
                server.turnAway(guest.id) { it.tell(LocalNotice.JoinTimedOut) }
            } else if (waited >= WAITING_TOLD_AFTER && !waiting.isTold) {
                waiting.isTold = true
                Screen(server.outputTo(guest.id)).tell(LocalNotice.WaitingToJoin)
            }
        }
    }

    /** Returns how long it is until [seeToWaiting] has something to do, or [Duration.INFINITE] if nothing waits. */
    fun timeUntilDue(): Duration {
        val joins = pending.values.map { it.since + if (it.isTold) JOIN_GIVEN_UP_AFTER else WAITING_TOLD_AFTER }
        val due = (joins + butlers.values.mapNotNull { it.dueAt() }).minOrNull()
        return due?.let { (it - clock()).coerceAtLeast(Duration.ZERO) } ?: Duration.INFINITE
    }

    /** Checks out everyone, and tells those who still wait, as the server stops. */
    fun shutDown() {
        for (guest in pending.values.map { it.guest }) {
            guest.log.joinAbandoned(guest.username, "server shutdown")
            withdraw(guest)
            Screen(server.outputTo(guest.id)).end(LocalNotice.ShuttingDown)
            server.closeNow(guest.id)
        }
        checkOutAll(LeaveReason.Shutdown)
    }

    private fun checkOutAll(leaveReason: LeaveReason) {
        // Over a copy, as each visit that ends is taken out.
        for (butler in butlers.values.toList()) checkOut(butler, leaveReason)
    }

    private fun admit(guest: Guest, answer: List<ClubEvent>) {
        val first = answer.first() as? ClubEvent.Answer ?: error(JOIN_ANSWERED_FIRST)
        when (first) {
            is ClubEvent.Welcome -> {
                guest.log.welcomed(first)
                val presence = guest.id.presence(node)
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

    // Someone who waits can only go: whatever they type is dropped.
    private fun handleWaiting(guest: Guest, event: ConnectionEvent.FromClient) {
        val why = when (event) {
            is ConnectionEvent.Received -> if (event.isEndOfInput) "end of input" else return
            is ConnectionEvent.Overflowed -> "too much waiting to be handled"
            is ConnectionEvent.Ended -> "connection lost"
        }
        // A full input is told why, as it is to someone who is in; a full output isn't read.
        if (event is ConnectionEvent.Overflowed && event.buffer == Buffer.INPUT) {
            Screen(server.outputTo(guest.id)).tell(LocalNotice.InputOverflow)
        }
        guest.log.joinAbandoned(guest.username, why)
        withdraw(guest)
        server.closeNow(guest.id)
    }

    // The join is with the club still, so the leave follows it, lest the person stays in once it is answered.
    private fun withdraw(guest: Guest) {
        val presence = guest.id.presence(node)
        pending.remove(presence)
        mailroom.send(ClubCommand.LeaveClub(presence))
    }

    // The person's butler, with their screen.
    private fun butlerOf(id: ClientId, log: VisitLog, badge: Badge): Butler {
        val screen = Screen(output = server.outputTo(id), profile = { badge.profile })
        return Butler(id, log, server, badge, screen, mailroom, floodGuard, pickColor, WaitingLines(clock))
    }

    private fun checkOut(butler: Butler, leaveReason: LeaveReason) {
        butler.end(leaveReason)
        mailroom.send(ClubCommand.LeaveClub(butler.presence))
        butlers.remove(butler.presence)
    }
}
