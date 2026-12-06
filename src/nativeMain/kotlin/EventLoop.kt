package io.github.dandidev.sshc

import io.github.dandidev.sshc.cluster.Cluster
import io.github.dandidev.sshc.house.Clubhouse
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.ssh.SshServer

/**
 * The event loop of the one thread that owns all libssh and club state, so that nothing needs locks. It only decides
 * when: it sleeps until the SSH side has events for it, gives them to the [house], which knows where each goes, and
 * has the [cluster] do what is due between the events and then the house hand out what the club said, so what a
 * person caused reaches the others in the same round.
 */
internal class EventLoop(
    private val server: SshServer,
    private val house: Clubhouse,
    private val cluster: Cluster,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    /** Runs the loop until shutdown is requested. */
    fun run() {
        while (true) {
            // A round serves all it causes, so there is nothing to do until the next SSH event or the house's next time.
            val events = server.awaitEvents(minOf(house.timeUntilDue(), cluster.timeUntilDue()))
            if (tryConsumeShutdownRequest()) {
                events.forEach(house::handleAtShutdown)
                break
            }
            events.forEach(house::handle)   // before the club's events, so the others see a departure at once
            cluster.advance()
            house.deliver()
        }

        house.close()
        cluster.advance() // once, so that the leaves of the house are sent if they can be at once
        cluster.close()
        Log.info(ProgramLogEvent.STOP, "reactor stopped")
    }
}
