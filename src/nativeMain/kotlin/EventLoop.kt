package io.github.dandidev.sshc

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.house.Clubhouse
import kotlin.time.Duration

/**
 * The event loop of the one thread that owns all libssh and club state, so that nothing needs locks. It only decides
 * when: it sleeps until the SSH side has events for it, gives them to the [Clubhouse], which knows where each goes, and
 * has the house hand out what the club said after them, so what a person caused reaches the others in the same round.
 */
internal class EventLoop(
    private val server: SshServer,
    private val club: Club,
    private val clock: () -> Duration,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    private val house = Clubhouse(server, club, FloodGuard(clock))

    /** Runs the loop until shutdown is requested. */
    fun run() {
        while (true) {
            // A round serves all it causes, so there is nothing to do until the next SSH event.
            val events = server.awaitEvents(Duration.INFINITE)
            if (tryConsumeShutdownRequest()) {
                // A client that has just got through the SSH login is the program's, so it hears of the shutdown like
                // everyone; a connection that ended or overflowed ends as it did, and only lines are no longer served.
                events.filterNot { it is ConnectionEvent.Received }.forEach(house::handle)
                break
            }
            events.forEach(house::handle)   // before the club's events, so the others see a departure at once
            house.deliver()
        }

        house.close()
        Log.info(ProgramLogEvent.STOP, "reactor stopped")
    }
}
