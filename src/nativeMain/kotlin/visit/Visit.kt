package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.command.LineHandler
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.screen.Notice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.DropReason
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog

private const val EXIT_STATUS_OK = 0

/** Returns the presence in the chat that the connection of [this] stays as. */
internal fun ClientId.presence(): Presence = Presence(number)

/** Returns what a screen of [client] writes to: the text goes out over this server. */
internal fun SshServer.outputTo(client: ClientId): (String) -> Unit = { send(client, it.encodeToByteArray()) }

/**
 * One person's time in the chat over one connection, the [client]'s, from the welcome to its one end: what the
 * connection does it shows on the person's screen or gives to a [LineHandler], and [end] is all that follows when
 * it is over. The person is named by [fingerprint]. Messages pass the [floodGuard] under that key, so a new login
 * doesn't start with a fresh allowance. Reactor thread only.
 */
internal class Visit(
    val client: ClientId,
    private val fingerprint: Fingerprint,
    private val log: VisitLog,
    private val server: SshServer,
    private val chat: Chat,
    private val floodGuard: FloodGuard,
    pickColor: () -> NickColor,
) {
    /** The name the chat knows the person's stay by. */
    val presence = client.presence()

    private val screen = Screen(output = server.outputTo(client), profile = { profile })
    private val lineHandler = LineHandler(presence, chat, screen, log, pickColor)

    // Only for as long as the person is in the chat: reading it later is a fault.
    private val profile: Profile
        get() = checkNotNull(chat.profileOrNull(presence)) { "only someone in the chat has a profile" }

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

    /** Shows the person the [events] of what happened in the chat. */
    fun show(events: List<ChatEvent>) = screen.show(events)

    /**
     * Ends the visit for [leaveReason], which is the last call: at a shutdown the person is told, the log gets its
     * line, the person leaves the chat, and the connection is closed at once, with exit status 0 after a quit.
     */
    fun end(leaveReason: LeaveReason) {
        if (leaveReason == LeaveReason.Shutdown) screen.end(Notice.ShuttingDown)
        log.left(leaveReason, profile.nick) // while the chat still knows the nick
        chat.apply(ChatCommand.LeaveChat(presence))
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
        FloodGuard.Verdict.Allowed -> if (lineHandler.handle(line)) null else LeaveReason.Quit
        FloodGuard.Verdict.Refused -> {
            screen.tell(Notice.TooManyMessages)
            null
        }
        FloodGuard.Verdict.Flooding -> {
            screen.tell(Notice.Flooding)
            LeaveReason.Dropped(DropReason.FLOODING)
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
            screen.tell(Notice.InputOverflow)
            LeaveReason.Dropped(DropReason.INPUT_OVERFLOW)
        }
        Buffer.OUTPUT -> LeaveReason.Dropped(DropReason.NOT_READING)
    }
}
