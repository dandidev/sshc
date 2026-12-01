package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.visitlog.LeaveReason

/**
 * The visits in progress, by connection and by key: the [doorman] decides who gets one, the registry passes each
 * what is for it, and takes out the one that ends. One key has one visit, as the chat admits a key once. Reactor
 * thread only.
 */
internal class VisitRegistry(private val doorman: Doorman) {
    private val visits = linkedMapOf<ClientId, Visit>()
    private val visitsByFingerprint = mutableMapOf<Fingerprint, Visit>() // the same visits, for the chat's events

    /**
     * Acts on [event]: a login may start a visit, and anything else goes to the visit of its connection, if it has
     * one still, which it may end.
     */
    fun handle(event: ConnectionEvent) {
        if (event is ConnectionEvent.LoggedIn) {
            open(event.client)
            return
        }
        val visit = visits[event.clientId] ?: return
        visit.handle(event)?.let { end(visit, it) }
    }

    /** Shows each person who has a visit what [events] holds for their key. */
    fun show(events: Map<Fingerprint, List<ChatEvent>>) {
        for ((fingerprint, theirs) in events) visitsByFingerprint[fingerprint]?.show(theirs)
    }

    /** Ends every visit, as the server stops. */
    fun shutDown() {
        // Over a copy, as each visit that ends is taken out.
        for (visit in visits.values.toList()) end(visit, LeaveReason.Shutdown)
    }

    private fun open(client: Client) {
        val visit = doorman.admitOrNull(client) ?: return
        visits[visit.client] = visit
        visitsByFingerprint[visit.fingerprint] = visit
    }

    private fun end(visit: Visit, leaveReason: LeaveReason) {
        visit.end(leaveReason)
        visits.remove(visit.client)
        visitsByFingerprint.remove(visit.fingerprint)
    }
}
