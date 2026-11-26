package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.SshEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.ssh.WAIT_WITHOUT_LIMIT
import kotlin.time.Duration

private const val POLL_WITHOUT_WAITING = 0

/**
 * The event loop of the one thread that owns all libssh and chat state, so that nothing needs locks. It only
 * decides when: it sleeps until the [server] has events for it, and serves those before the users'
 * events, so what a person caused reaches the others in the same round.
 */
internal class EventLoop(
    private val server: SshServer,
    private val clock: () -> Duration,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    // Users, not visits: a user's first events come while it joins, before it has a visit.
    private val usersWithEvents = ArrayDeque<User>()
    private val chat = Chat(onEvents = usersWithEvents::add)
    private val visits = VisitRegistry(chat, LocalCommandLog(chat), FloodGuard(clock))

    /** Runs the loop until shutdown is requested. */
    fun run() {
        while (true) {
            val events = server.awaitEvents(if (usersWithEvents.isNotEmpty()) POLL_WITHOUT_WAITING else WAIT_WITHOUT_LIMIT)
            if (tryConsumeShutdownRequest()) {
                // A client that has just logged in is the program's, so it hears of the shutdown like everyone.
                events.filterIsInstance<SshEvent.LoggedIn>().forEach { letIn(it.client) }
                break
            }
            events.forEach(::handle)         // before the users' events, so the others see a departure at once
            serveEvents()
        }

        visits.shutDownAll()
        Log.info(ProgramLogEvent.STOP, "reactor stopped")
    }

    private fun handle(event: SshEvent) {
        if (event is SshEvent.LoggedIn) return letIn(event.client)
        val visit = visits.visitOrNull(event.client) ?: return
        if (visit.isClosed) return
        when (event) {
            is SshEvent.Received -> visit.processReceived(event.chunks, event.isEndOfInput)
            is SshEvent.Overflowed -> visit.handleOverflow(event.buffer)
            is SshEvent.Ended -> visit.endConnection(event.error)
            is SshEvent.LoggedIn -> {}
        }
        visits.closeIfOver(visit)
    }

    private fun letIn(client: ClientConnection) {
        val visit = visits.openOrNull(client) ?: return
        // What piled up while the person had no visit gave no signal when it came after the first event.
        usersWithEvents += visit.user
    }

    // Only those signalled before this started; a departure on the way adds them to the next round.
    private fun serveEvents() {
        repeat(usersWithEvents.size) {
            val visit = visits.visitOrNull(usersWithEvents.removeFirst()) ?: return@repeat
            if (!visit.shouldClose) visit.showEvents()
        }
    }
}
