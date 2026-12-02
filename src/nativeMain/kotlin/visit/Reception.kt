package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.visitlog.LeaveReason

/**
 * The front desk for everyone inside: the visits in progress, by the presence each stays as. It passes each visit what
 * is for it and checks out the one that ends. Who comes in is the [Doorman]'s, whose visits are checked in here.
 * Reactor thread only.
 */
internal class Reception {
    private val visits = linkedMapOf<Presence, Visit>()

    /** Takes in [visit], whose person the doorman has let in. */
    fun checkIn(visit: Visit) {
        visits[visit.presence] = visit
    }

    /** Passes [event] to the visit of its connection, if it has one still, and checks it out if that ends it. */
    fun handle(event: ConnectionEvent) {
        val visit = visits[event.clientId.presence()] ?: return
        visit.handle(event)?.let { checkOut(visit, it) }
    }

    /** Shows each person who has a visit what [events] holds for their presence. */
    fun show(events: Map<Presence, List<ChatEvent>>) {
        for ((presence, theirs) in events) visits[presence]?.show(theirs)
    }

    /** Checks out every visit, as the server stops. */
    fun shutDown() {
        // Over a copy, as each visit that ends is taken out.
        for (visit in visits.values.toList()) checkOut(visit, LeaveReason.Shutdown)
    }

    private fun checkOut(visit: Visit, leaveReason: LeaveReason) {
        visit.end(leaveReason)
        visits.remove(visit.presence)
    }
}
