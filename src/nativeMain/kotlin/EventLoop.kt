package io.github.dandidev.sshc

import io.github.dandidev.sshc.cluster.Cluster
import io.github.dandidev.sshc.house.Clubhouse
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.ssh.SshServer

/** Why the event loop ended. */
internal enum class LoopEnd {
    /** A shutdown was asked for. */
    SHUTDOWN,

    /** The node has been cut off from the cluster too long. */
    CUT_OFF,
}

/**
 * The event loop of the one thread that owns all libssh and club state, so that nothing needs locks. It only decides
 * when: it sleeps until the SSH side has events for it, gives them to the [house], which knows where each goes, and
 * has the [cluster] do what is due between the events and then the house hand out what the club said, so what a
 * person caused reaches the others in the same round. It ends when a shutdown is asked for, or when the cluster takes
 * this node for cut off.
 */
internal class EventLoop(
    private val server: SshServer,
    private val house: Clubhouse,
    private val cluster: Cluster,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    /** Runs the loop until shutdown is requested or the node is cut off, and returns which. */
    fun run(): LoopEnd {
        val end: LoopEnd
        while (true) {
            // A round serves all it causes, so there is nothing to do until the next SSH event or the house's next time.
            val events = server.awaitEvents(minOf(house.timeUntilDue(), cluster.timeUntilDue()))
            if (tryConsumeShutdownRequest()) {
                events.forEach(house::handleAtShutdown)
                end = LoopEnd.SHUTDOWN
                break
            }
            events.forEach(house::handle)   // before the club's events, so the others see a departure at once
            cluster.advance()
            house.deliver()
            if (cluster.isCutOff) {
                Log.error(ProgramLogEvent.CLUSTER, "no leader for too long: this node is cut off and stops")
                end = LoopEnd.CUT_OFF
                break
            }
        }

        if (end == LoopEnd.SHUTDOWN) house.close() else house.giveUp()
        cluster.advance() // once, so that the leaves of the house are sent if they can be at once
        cluster.close()
        Log.info(ProgramLogEvent.STOP, "reactor stopped")
        return end
    }
}
