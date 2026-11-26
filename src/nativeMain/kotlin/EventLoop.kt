package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.SshServer
import kotlin.time.Duration

private const val POLL_WITHOUT_WAITING = 0

/**
 * The event loop of the one thread that owns all libssh and chat state, so that nothing needs locks. It only
 * decides when: it sleeps until a client signals or the [schedule] says to wake, and serves input before
 * events, so what a person caused reaches the others in the same round.
 */
internal class EventLoop(
    private val server: SshServer,
    private val clock: () -> Duration,
    private val schedule: WakeSchedule,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    private val visitsWithActivity = ArrayDeque<Visit>()
    // Users, not visits: a user's first events come while it joins, before it has a visit.
    private val usersWithEvents = ArrayDeque<User>()
    private val chat = Chat(onEvents = usersWithEvents::add)
    private val visits = VisitRegistry(chat, LocalCommandLog(chat), FloodGuard(clock))

    /** Runs the loop until shutdown is requested. */
    fun run() {
        var hasMoreWork = false
        while (true) {
            // Sending can run the poll, so signals can have arrived since they were last served.
            val hasWork = hasMoreWork || visitsWithActivity.isNotEmpty() || usersWithEvents.isNotEmpty()
            server.waitForEvents(if (hasWork) POLL_WITHOUT_WAITING else schedule.untilNextWake(clock()))
            if (tryConsumeShutdownRequest()) break
            // Read before anyone looks at a deadline, so that what is forgotten here is due for whoever looks.
            schedule.dropPassed(clock())

            server.processLogins().forEach(::letIn)
            hasMoreWork = server.hasPendingLoginWork
            serveActivity()                  // before events, so the others see a departure at once
            serveEvents()
        }

        visits.shutDownAll()
        Log.info(ProgramLogEvent.STOP, "reactor stopped")
    }

    private fun letIn(client: ClientConnection) {
        val visit = visits.openOrNull(client) ?: return
        client.notifyOnActivity(onActivity = { visitsWithActivity += visit }) // after the welcome, which comes first
        // What piled up while the person had no visit gave no signal when it came after the first event.
        usersWithEvents += visit.user
    }

    // Only those signalled before this started, as in serveEvents.
    private fun serveActivity() {
        repeat(visitsWithActivity.size) {
            val visit = visitsWithActivity.removeFirst()
            if (!visit.isClosed) {
                visit.processReceived()
                visit.flush()
                visits.closeIfOver(visit)
            }
        }
    }

    // Only those signalled before this started: sending can't add to this round.
    private fun serveEvents() {
        repeat(usersWithEvents.size) {
            val visit = visits.visitOrNull(usersWithEvents.removeFirst()) ?: return@repeat
            if (!visit.shouldClose) {
                visit.showEvents()
                visit.flush()
                visits.closeIfOver(visit) // sending can end it, as when the client isn't reading
            }
        }
    }
}
