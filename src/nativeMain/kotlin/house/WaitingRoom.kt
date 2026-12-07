package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import kotlin.time.Duration

/**
 * Where the guests whose join the club hasn't answered yet wait, each as a [PendingGuest] timed by [clock]: it tells
 * them that they wait, gives their join up when it takes too long, and lets them go if they do, telling the club
 * through the [mailroom] so that they don't stay in once it answers. They are not in the house, so what they type is
 * dropped. There are no more of them than connections, which is the limit. Reactor thread only.
 */
internal class WaitingRoom(
    private val server: SshServer,
    private val mailroom: Mailroom,
    private val clock: () -> Duration,
) {
    private val pending = linkedMapOf<Presence, PendingGuest>()

    /** Has [guest], who is in the club as [presence] once it answers, wait from now on. */
    fun wait(presence: Presence, guest: Guest) {
        pending[presence] = PendingGuest(guest, Waiting(clock()))
    }

    /** Takes [presence] out of the room and returns the guest, or null if it isn't waiting. */
    fun takeOrNull(presence: Presence): Guest? = pending.remove(presence)?.guest

    /**
     * Handles [event] of [presence] if it is waiting, which is all that is done with it, and returns whether it is:
     * a guest who waits can only go, and goes if the event says so.
     */
    fun tryHandle(presence: Presence, event: ConnectionEvent.FromClient): Boolean {
        val guest = pending[presence]?.guest ?: return false
        val why = when (event) {
            is ConnectionEvent.Received -> if (event.isEndOfInput) "end of input" else return true
            is ConnectionEvent.Overflowed -> "too much waiting to be handled"
            is ConnectionEvent.Ended -> "connection lost"
        }
        // A full input is told why, as it is to someone who is in; a full output isn't read.
        if (event is ConnectionEvent.Overflowed && event.buffer == Buffer.INPUT) {
            Screen(server.outputTo(guest.id)).tell(LocalNotice.InputOverflow)
        }
        guest.log.joinAbandoned(guest.username, why)
        withdraw(presence)
        server.closeNow(guest.id)
        return true
    }

    /** Tells the guests who have waited long enough that they wait, and gives up the joins that took too long. */
    fun seeToWaiting() {
        val now = clock()
        // Over a copy of the pairs, as each join that is given up is taken out: a copy of the entries would still read the map.
        for ((presence, pendingGuest) in pending.toList()) {
            val guest = pendingGuest.guest
            val waiting = pendingGuest.waiting
            if (waiting.isGivenUp(now)) {
                guest.log.joinTimedOut(guest.username)
                withdraw(presence)
                server.turnAway(guest.id) { it.tell(LocalNotice.JoinTimedOut) }
            } else if (waiting.isToBeTold(now)) {
                waiting.markTold()
                Screen(server.outputTo(guest.id)).tell(LocalNotice.WaitingToJoin)
            }
        }
    }

    /** Returns when [seeToWaiting] next has something to do, or null if no one waits. */
    fun dueAt(): Duration? = pending.values.minOfOrNull { it.waiting.dueAt }

    /** Tells every guest who still waits that the server stops, and closes them. */
    fun shutDown() {
        for ((presence, pendingGuest) in pending.toList()) {
            val guest = pendingGuest.guest
            guest.log.joinAbandoned(guest.username, "server shutdown")
            withdraw(presence)
            Screen(server.outputTo(guest.id)).end(LocalNotice.ShuttingDown)
            server.closeNow(guest.id)
        }
    }

    // The join is with the club still, so the leave follows it, lest the person stays in once it is answered.
    private fun withdraw(presence: Presence) {
        pending.remove(presence)
        mailroom.send(ClubCommand.LeaveClub(presence))
    }
}
