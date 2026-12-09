package io.github.dandidev.sshc

import io.github.dandidev.sshc.house.Clubhouse
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.ssh.SshServer

/**
 * The event loop of the one thread that owns all libssh and club state, so that nothing needs locks. It only decides
 * when: it sleeps until the SSH side has events for it, gives them to the [house], which knows where each goes, and
 * has the [beat] do what is due between the events and then the house hand out what the club said, so what a
 * person caused reaches the others in the same round. It ends when [stopRequestOrNull] gives a request.
 */
internal class EventLoop(
    private val server: SshServer,
    private val house: Clubhouse,
    private val beat: Beat,
    private val stopRequestOrNull: () -> StopRequest?,
) {
    /** Runs the loop until a stop is requested, and returns the request. */
    fun run(): StopRequest {
        val stop = serveUntilStop()
        if (stop is StopRequest.Lost) house.giveUp() else house.close()
        beat.advance() // once, so that the leaves of the house are sent if they can be at once
        beat.close()
        Log.info(ProgramLogEvent.STOP, "reactor stopped")
        return stop
    }

    private fun serveUntilStop(): StopRequest {
        while (true) {
            // A round serves all it causes, so there is nothing to do until the next SSH event or the house's next time.
            val events = server.awaitEvents(minOf(house.timeUntilDue(), beat.timeUntilDue()))
            stopRequestOrNull()?.let {
                events.forEach(house::handleAtShutdown)
                return it
            }
            events.forEach(house::handle)   // before the club's events, so the others see a departure at once
            beat.advance()
            house.deliver()
            stopRequestOrNull()?.let { return it }
        }
    }
}
