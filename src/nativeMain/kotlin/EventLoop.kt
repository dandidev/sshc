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
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    private val sessionsWithInput = ArrayDeque<ClientSession>()
    // Users, not sessions: a user's first events come while it joins, before it has a session.
    private val usersWithEvents = ArrayDeque<User>()
    private val sessions = Sessions(Chat(onEvents = usersWithEvents::add), FloodGuard(clock), logQueue)
    private var lastHousekeeping = clock()

    /** Runs the loop until shutdown is requested. */
    fun run() {
        var hasMoreWork = false
        while (true) {
            // Sending can run the poll, so signals can have arrived since they were last served.
            val hasWork = hasMoreWork || sessionsWithInput.isNotEmpty() || usersWithEvents.isNotEmpty()
            server.waitForActivity(if (hasWork) POLL_WITHOUT_WAITING else untilHousekeeping())
            if (tryConsumeShutdownRequest()) break

            server.advanceLogins().forEach(::letIn)
            hasMoreWork = server.hasMoreLoginWork
            serveInputs()                  // before events, so the others see a departure at once
            serveEvents()
            if (untilHousekeeping() == 0) doHousekeeping()
        }

        sessions.shutDownAll()
        logQueue.enqueue("Reactor stopped.")
    }

    private fun letIn(client: SshClient) {
        val session = sessions.open(client) ?: return
        client.listen(onInput = { sessionsWithInput += session }) // after the welcome, which comes first
    }

    // Only those signalled before this started, as in serveEvents.
    private fun serveInputs() {
        repeat(sessionsWithInput.size) {
            val session = sessionsWithInput.removeFirst()
            if (!session.isClosed) {
                session.processInput()
                session.sendOutput()
                sessions.closeIfOver(session)
            }
        }
    }

    // Only those signalled before this started: sending can't add to this round.
    private fun serveEvents() {
        repeat(usersWithEvents.size) {
            val session = sessions.sessionOrNull(usersWithEvents.removeFirst()) ?: return@repeat
            if (!session.shouldClose) {
                session.deliverEvents()
                session.sendOutput()
            }
        }
    }

    private fun untilHousekeeping(): Int {
        val elapsed = (clock() - lastHousekeeping).inWholeMilliseconds
        return (HOUSEKEEPING_INTERVAL_MS - elapsed).coerceAtLeast(0).toInt()
    }

    private fun doHousekeeping() {
        lastHousekeeping = clock()
        for (session in sessions.all.toList()) {
            session.sendOutput()
            sessions.closeIfOver(session)
        }
    }
}
