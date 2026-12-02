package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.command.Butler
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.DropReason
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog

private const val EXIT_STATUS_OK = 0
private const val EXIT_STATUS_REFUSED = 1

/** Returns the presence in the chat that the connection of [this] stays as. */
internal fun ClientId.presence(): Presence = Presence(number)

/** Returns what a screen of [client] writes to: the text goes out over this server. */
internal fun SshServer.outputTo(client: ClientId): (String) -> Unit = { send(client, it.encodeToByteArray()) }

/** Returns the fingerprint of the key [this] logged in with, with its short form. */
internal fun Client.fingerprint(): Fingerprint = Fingerprint(keyFingerprint, shortKeyFingerprint)

/** Tells [client], on a screen of its own that [tell] writes to, why it is not let in, and closes it with exit status 1. */
internal fun SshServer.turnAway(client: ClientId, tell: (Screen) -> Unit) {
    tell(Screen(outputTo(client)))
    closeNow(client, exitStatus = EXIT_STATUS_REFUSED)
}

/**
 * One person's time in the chat over one connection, the [client]'s, from the welcome to its one end: what the
 * connection does it shows on the person's screen or gives to a [Butler], and [end] is all that follows when
 * it is over. The person is named by [fingerprint], and looks like [profile] at first. Messages pass the [floodGuard]
 * under that key, so a new login doesn't start with a fresh allowance. The person speaks to the chat with their [badge], and the answers to a line are shown before its prompt. Reactor thread only.
 */
internal class Visit(
    val client: ClientId,
    private val fingerprint: Fingerprint,
    profile: Profile,
    private val log: VisitLog,
    private val server: SshServer,
    private val badge: Badge,
    private val floodGuard: FloodGuard,
    pickColor: () -> NickColor,
) {
    /** The name the chat knows the person's stay by. */
    val presence = badge.presence

    // How the person looks now, as the chat has told them: the prompt shows it.
    private var profile = profile

    private val screen = Screen(output = server.outputTo(client), profile = { this.profile })
    private val butler = Butler(badge, screen, log, nick = { profile.nick }, pickColor)

    /**
     * Acts on what [event] tells of the connection, and returns why the visit ends as soon as something in it ends it,
     * leaving the rest alone, or null if it goes on.
     */
    fun handle(event: ConnectionEvent): LeaveReason? = when (event) {
        is ConnectionEvent.Received -> receive(event.chunks, event.isEndOfInput)
        is ConnectionEvent.Overflowed -> handleOverflow(event.buffer)
        is ConnectionEvent.Ended -> LeaveReason.Lost(event.error)
        is ConnectionEvent.LoggedIn -> null // the login came before the visit
    }

    /** Shows the person the [events] of what happened in the chat, while they may be typing. */
    fun show(events: List<ChatEvent>) {
        events.forEach(::follow)
        screen.show(events)
    }

    /**
     * Ends the visit for [leaveReason], which is the last call: at a shutdown the person is told, the log gets its
     * line, the person leaves the chat, and the connection is closed at once, with exit status 0 after a quit.
     */
    fun end(leaveReason: LeaveReason) {
        if (leaveReason == LeaveReason.Shutdown) screen.end(LocalNotice.ShuttingDown)
        log.left(leaveReason, profile.nick) // while the chat still knows the nick
        badge.send(ChatCommand::LeaveChat)
        server.closeNow(client, exitStatus = EXIT_STATUS_OK.takeIf { leaveReason == LeaveReason.Quit })
    }

    // The end of the input takes effect after what came before it.
    private fun receive(chunks: List<ByteArray>, isEndOfInput: Boolean): LeaveReason? {
        for (bytes in chunks) {
            read(bytes)?.let { return it }
        }
        return if (isEndOfInput) handleInputEnd() else null
    }

    // A line that ends the visit stops the rest, and gets no prompt.
    private fun read(bytes: ByteArray): LeaveReason? {
        var leaveReason: LeaveReason? = null
        screen.read(bytes) { line ->
            leaveReason = handleLine(line)
            leaveReason == null
        }
        return leaveReason
    }

    // Every typed line counts, so that a reply, which can be much longer than the line, is no way to flood.
    private fun handleLine(line: String): LeaveReason? = when (floodGuard.check(fingerprint)) {
        FloodGuard.Verdict.Allowed -> if (butler.handle(line)) answered() else LeaveReason.Quit
        FloodGuard.Verdict.Refused -> {
            screen.tell(LocalNotice.TooManyMessages)
            null
        }
        FloodGuard.Verdict.Flooding -> {
            screen.tell(LocalNotice.Flooding)
            LeaveReason.Dropped(DropReason.FLOODING)
        }
    }

    // The chat answers at once, so the answer to the line is shown before its prompt.
    private fun answered(): LeaveReason? {
        val answers = badge.takeAnswers()
        answers.forEach(::follow)
        screen.reply(answers)
        return null
    }

    // What the person is told of themselves changes how they look, and what the log is told.
    private fun follow(event: ChatEvent) {
        when (event) {
            is ChatEvent.Welcome -> profile = event.profile
            is ChatEvent.NickChanged -> if (event.fingerprint == fingerprint) {
                profile = event.profile
                log.renamed(event)
            }
            is ChatEvent.NickRefused -> log.renameRefused(event)
            is ChatEvent.ColorChanged -> profile = event.profile
            else -> {}
        }
    }

    // The person won't send anything more: for them, that's the same as a quit.
    private fun handleInputEnd(): LeaveReason {
        // So that what the client prints next doesn't follow the prompt.
        screen.end()
        return LeaveReason.Quit
    }

    // A full input is told why, once, as the server reports it once; a full output isn't read.
    private fun handleOverflow(buffer: Buffer): LeaveReason = when (buffer) {
        Buffer.INPUT -> {
            screen.tell(LocalNotice.InputOverflow)
            LeaveReason.Dropped(DropReason.INPUT_OVERFLOW)
        }
        Buffer.OUTPUT -> LeaveReason.Dropped(DropReason.NOT_READING)
    }
}
