package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.ssh.SshServer
import kotlin.time.Duration

// How often to check what gives no signal: dropped sockets, deadlines and output that had no room.
internal const val HOUSEKEEPING_INTERVAL_MS = 500L
private const val POLL_WITHOUT_WAITING = 0

/**
 * The event loop of the one thread that owns all libssh and chat state, so that nothing needs locks. It only
 * decides when: input before events, so what a person caused reaches the others in the same round.
 */
internal class EventLoop(
    private val server: SshServer,
    private val logQueue: LogQueue,
    private val clock: () -> Duration,
    lostGrace: Duration,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    private val visitsWithActivity = ArrayDeque<Visit>()
    // Users, not visits: a user's first events come while it joins, before it has a visit.
    private val usersWithEvents = ArrayDeque<User>()
    private val chat = Chat(onEvents = usersWithEvents::add)
    private val visits = VisitRegistry(chat, LocalCommandLog(chat), FloodGuard(clock), logQueue, clock, lostGrace)
    private var lastHousekeeping = clock()

    /** Runs the loop until shutdown is requested. */
    fun run() {
        var hasMoreWork = false
        while (true) {
            // Sending can run the poll, so signals can have arrived since they were last served.
            val hasWork = hasMoreWork || visitsWithActivity.isNotEmpty() || usersWithEvents.isNotEmpty()
            server.waitForActivity(if (hasWork) POLL_WITHOUT_WAITING else untilHousekeeping())
            if (tryConsumeShutdownRequest()) break

            server.advanceLogins().forEach(::letIn)
            hasMoreWork = server.hasMoreLoginWork
            serveInputs()                  // before events, so the others see a departure at once
            serveEvents()
            if (untilHousekeeping() == 0) doHousekeeping()
        }

        visits.shutDownAll()
        logQueue.enqueue("Reactor stopped.")
    }

    private fun letIn(client: SshClient) {
        val visit = visits.open(client) ?: return
        client.listen(onActivity = { visitsWithActivity += visit }) // after the welcome, which comes first
        // What piled up while the person had no visit gave no signal when it came after the first event.
        usersWithEvents += visit.user
    }

    // Only those signalled before this started, as in serveEvents.
    private fun serveInputs() {
        repeat(visitsWithActivity.size) {
            val visit = visitsWithActivity.removeFirst()
            if (!visit.isClosed) {
                visit.processInput()
                visit.sendOutput()
                visits.closeIfOver(visit)
            }
        }
    }

    // Only those signalled before this started: sending can't add to this round.
    private fun serveEvents() {
        repeat(usersWithEvents.size) {
            val visit = visits.visitOrNull(usersWithEvents.removeFirst()) ?: return@repeat
            if (!visit.shouldClose) {
                visit.deliverEvents()
                visit.sendOutput()
            }
        }
    }

    private fun untilHousekeeping(): Int {
        val elapsed = (clock() - lastHousekeeping).inWholeMilliseconds
        return (HOUSEKEEPING_INTERVAL_MS - elapsed).coerceAtLeast(0).toInt()
    }

    private fun doHousekeeping() {
        lastHousekeeping = clock()
        for (visit in visits.all.toList()) {
            visit.sendOutput()
            visits.closeIfOver(visit)
        }
        visits.proposeDueLeaves()
    }
}
