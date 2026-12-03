package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.DropReason
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog

private const val EXIT_STATUS_OK = 0

/**
 * One person's time in the club over one connection, the [client]'s, from the welcome to its one end: what the
 * connection does it shows on the person's screen or, line by line as the [floodGuard] allows, gives to their
 * [Butler], who takes what is for the club to the [mailroom], and [end] is all that follows when it is over. The
 * person wears their [badge], which says who they are and how they look; lines pass the guard under their key, so a
 * new login doesn't start with a fresh allowance. Reactor thread only.
 */
internal class Visit(
    val client: ClientId,
    private val log: VisitLog,
    private val server: SshServer,
    private val badge: Badge,
    private val mailroom: Mailroom,
    private val floodGuard: FloodGuard,
    pickColor: () -> NickColor,
) {
    /** The name the club knows the person's stay by. */
    val presence = badge.presence

    private val screen = Screen(output = server.outputTo(client), profile = { badge.profile })
    private val butler = Butler(badge, mailroom, screen, log, pickColor)

    /**
     * Acts on what [event] tells of the connection, and returns why the visit ends as soon as something in it ends it,
     * leaving the rest alone, or null if it goes on.
     */
    fun handle(event: ConnectionEvent.FromClient): LeaveReason? = when (event) {
        is ConnectionEvent.Received -> receive(event.chunks, event.isEndOfInput)
        is ConnectionEvent.Overflowed -> handleOverflow(event.buffer)
        is ConnectionEvent.Ended -> LeaveReason.Lost(event.error)
    }

    /** Shows the person the [events] of what happened in the club, while they may be typing. */
    fun show(events: List<ClubEvent>) {
        badge.note(events)
        screen.show(events)
    }

    /**
     * Ends the visit for [leaveReason], which is the last call: at a shutdown the person is told, the log gets its
     * line, the person leaves the club, and the connection is closed at once, with exit status 0 after a quit.
     */
    fun end(leaveReason: LeaveReason) {
        if (leaveReason == LeaveReason.Shutdown) screen.end(LocalNotice.ShuttingDown)
        log.left(leaveReason, badge.profile.nick) // while the club still knows the nick
        mailroom.send(ClubCommand.LeaveClub(presence))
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
    private fun handleLine(line: String): LeaveReason? = when (floodGuard.check(badge.fingerprint)) {
        FloodGuard.Verdict.Allowed -> if (butler.handle(line)) null else LeaveReason.Quit
        FloodGuard.Verdict.Refused -> {
            screen.tell(LocalNotice.TooManyMessages)
            null
        }
        FloodGuard.Verdict.Flooding -> {
            screen.tell(LocalNotice.Flooding)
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
            screen.tell(LocalNotice.InputOverflow)
            LeaveReason.Dropped(DropReason.INPUT_OVERFLOW)
        }
        Buffer.OUTPUT -> LeaveReason.Dropped(DropReason.NOT_READING)
    }
}
