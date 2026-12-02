package io.github.dandidev.sshc

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visit.Doorman
import io.github.dandidev.sshc.visit.Reception
import kotlin.time.Duration

/**
 * The event loop of the one thread that owns all libssh and club state, so that nothing needs locks. It decides when
 * and where: it sleeps until the SSH side has events for it, gives a login to the [Doorman], who lets the person in or
 * not, and everything else to the [Reception], and serves those before the club's, so what a person caused reaches
 * the others in the same round.
 */
internal class EventLoop(
    private val server: SshServer,
    private val club: Club,
    private val clock: () -> Duration,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    private val reception = Reception(server, club, FloodGuard(clock))
    private val doorman = Doorman(server, reception)

    /** Runs the loop until shutdown is requested. */
    fun run() {
        while (true) {
            // A round serves all it causes, so there is nothing to do until the next SSH event.
            val events = server.awaitEvents(Duration.INFINITE)
            if (tryConsumeShutdownRequest()) {
                // A client that has just logged in is the program's, so it hears of the shutdown like everyone.
                events.filterIsInstance<ConnectionEvent.LoggedIn>().forEach(::handle)
                break
            }
            events.forEach(::handle)   // before the club's events, so the others see a departure at once
            reception.deliver()
        }

        reception.shutDown()
        Log.info(ProgramLogEvent.STOP, "reactor stopped")
    }

    // A person who logs in meets the doorman first, who hands them on to the reception if let in.
    private fun handle(event: ConnectionEvent) {
        if (event is ConnectionEvent.LoggedIn) doorman.admit(event.client) else reception.handle(event)
    }
}
