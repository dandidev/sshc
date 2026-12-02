package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visit.ChatEvents
import io.github.dandidev.sshc.visit.Doorman
import io.github.dandidev.sshc.visit.Reception
import kotlin.time.Duration

/**
 * The event loop of the one thread that owns all libssh and chat state, so that nothing needs locks. It decides when
 * and where: it sleeps until the SSH side has events for it, gives a login to the [Doorman], who lets the person in or
 * not, and everything else to the [Reception], and serves those before the chat's, so what a person caused reaches
 * the others in the same round.
 */
internal class EventLoop(
    private val server: SshServer,
    private val chat: Chat,
    private val clock: () -> Duration,
    private val tryConsumeShutdownRequest: () -> Boolean,
) {
    private val chatEvents = ChatEvents(chat)
    private val doorman = Doorman(server, chat, chatEvents, FloodGuard(clock))
    private val reception = Reception()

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
            events.forEach(::handle)   // before the chat's events, so the others see a departure at once
            reception.show(chatEvents.takeAll())
        }

        reception.shutDown()
        Log.info(ProgramLogEvent.STOP, "reactor stopped")
    }

    // A person who logs in meets the doorman first, and goes on to the reception if let in.
    private fun handle(event: ConnectionEvent) {
        if (event is ConnectionEvent.LoggedIn) doorman.admitOrNull(event.client)?.let(reception::checkIn)
        else reception.handle(event)
    }
}
