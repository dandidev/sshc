package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visit.LeaveReason
import io.github.dandidev.sshc.visit.VisitRegistry
import kotlin.time.Duration

/**
 * The event loop of the one thread that owns all libssh and chat state, so that nothing needs locks. It only
 * decides when: it sleeps until the SSH side has events for it, and serves those before the chat's, so what a person
 * caused reaches the others in the same round.
 */
internal class EventLoop(
    private val server: SshServer,
    private val chat: Chat,
    private val clock: () -> Duration,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    private val visits = VisitRegistry(server, chat, FloodGuard(clock))

    /** Runs the loop until shutdown is requested. */
    fun run() {
        while (true) {
            // A round serves all it causes, so there is nothing to do until the next SSH event.
            val events = server.awaitEvents(Duration.INFINITE)
            if (tryConsumeShutdownRequest()) {
                // A client that has just logged in is the program's, so it hears of the shutdown like everyone.
                events.filterIsInstance<ConnectionEvent.LoggedIn>().forEach { visits.openOrNull(it.client) }
                break
            }
            events.forEach(::handle)         // before the chat's events, so the others see a departure at once
            serveEvents()
        }

        visits.shutDownAll()
        Log.info(ProgramLogEvent.STOP, "reactor stopped")
    }

    private fun handle(event: ConnectionEvent) {
        if (event is ConnectionEvent.LoggedIn) {
            visits.openOrNull(event.client)
            return
        }
        val visit = visits.visitOrNull(event.clientId) ?: return
        val leaveReason = when (event) {
            is ConnectionEvent.Received -> visit.processReceived(event.chunks, event.isEndOfInput)
            is ConnectionEvent.Overflowed -> visit.handleOverflow(event.buffer)
            is ConnectionEvent.Ended -> LeaveReason.Lost(event.error)
            is ConnectionEvent.LoggedIn -> null
        }
        if (leaveReason != null) visits.end(visit, leaveReason)
    }

    private fun serveEvents() {
        for ((fingerprint, events) in chat.takeEvents()) {
            visits.visitOrNull(fingerprint)?.showEvents(events)
        }
    }
}
