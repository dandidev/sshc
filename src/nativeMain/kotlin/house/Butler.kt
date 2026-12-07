package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.command.HELP_ENTRIES
import io.github.dandidev.sshc.command.ParsedLine
import io.github.dandidev.sshc.command.parseLine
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

// What was in a person's pigeonhole, and the lines among those they were told wait that it answers.
private data class TakenMail(val events: List<ClubEvent>, val sentLines: List<String>)

/**
 * The personal servant of one person for their whole visit over one connection, the [client]'s. What the person sends
 * the butler takes, and carries out a line only as the house rules allow: the message limit of the [floodGuard], counted
 * under their key, so that a new login doesn't start with a fresh allowance, and what [parseLine] makes of it. What
 * changes the club goes to the [mailroom] under the presence on their [badge]; all the club says is brought onto the
 * badge and to the [screen]. [end] is all that follows on the connection when the visit is over. Whatever is random is
 * decided with [pickColor]. A line the club doesn't answer at once waits in [waitingLines]. The [Reception] puts it
 * together, and tells the club when it is over. Reactor thread only.
 */
internal class Butler(
    private val client: ClientId,
    private val log: VisitLog,
    private val server: SshServer,
    private val badge: Badge,
    private val screen: Screen,
    private val mailroom: Mailroom,
    private val floodGuard: FloodGuard,
    private val pickColor: () -> NickColor,
    /** The lines the club hasn't answered yet, which the [Reception] times. */
    val waitingLines: WaitingLines,
) {
    /** The name the club knows the person's stay by. */
    val presence: Presence get() = badge.presence

    /** Whether the club has let the person go without their asking, so that the visit is over. */
    val isRemoved: Boolean get() = badge.isRemoved

    /**
     * Acts on what [event] tells of the connection, and returns why the visit ends as soon as something in it ends it,
     * leaving the rest alone, or null if it goes on.
     */
    fun handle(event: ConnectionEvent.FromClient): LeaveReason? = when (event) {
        is ConnectionEvent.Received -> receive(event.chunks, event.isEndOfInput)
        is ConnectionEvent.Overflowed -> handleOverflow(event.buffer)
        is ConnectionEvent.Ended -> LeaveReason.Lost(event.error)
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

    /**
     * Carries out what [line] asks for, if the message limit allows one more, and returns why the visit ends, or null.
     * Every typed line counts, so that a reply, which can be much longer than the line, is no way to flood.
     */
    fun handleLine(line: String): LeaveReason? = when (floodGuard.check(badge.fingerprint)) {
        FloodGuard.Verdict.Allowed -> carryOut(line)
        FloodGuard.Verdict.Refused -> {
            screen.tell(LocalNotice.TooManyMessages)
            null
        }
        FloodGuard.Verdict.Flooding -> {
            screen.tell(LocalNotice.Flooding)
            LeaveReason.Dropped(DropReason.FLOODING)
        }
    }

    // A line the house rules let through; returns why the visit ends if the person asked to go with it.
    private fun carryOut(line: String): LeaveReason? = when (val parsed = parseLine(line)) {
        is ParsedLine.ForClub -> {
            mailroom.send(commandOf(parsed))
            waitingLines.add(line)
            bringAnswers()
            null
        }
        is ParsedLine.Local -> carryOutHere(parsed)
    }

    // The command, under the presence on the badge.
    private fun commandOf(parsed: ParsedLine.ForClub): ClubCommand = when (parsed) {
        is ParsedLine.ForClub.Message -> ClubCommand.Say(badge.presence, parsed.text)
        is ParsedLine.ForClub.ChangeNick -> ClubCommand.ChangeNick(badge.presence, parsed.nick)
        is ParsedLine.ForClub.ChangeColor -> ClubCommand.ChangeColor(badge.presence, parsed.color)
        ParsedLine.ForClub.RandomColor -> ClubCommand.ChangeColor(badge.presence, pickColor())
    }

    // What the club has answered by now is shown under the line, before its prompt. What waited in the person's
    // pigeonhole can hold news of the room too, which came in the same round before the line; it is shown with the
    // answer, in the order it came.
    private fun bringAnswers() {
        val mail = takeMail()
        mail.sentLines.forEach { screen.tell(LocalNotice.Sent(it)) }
        screen.reply(mail.events)
    }

    // What waits in the pigeonhole, noted on the badge and in the log, with the lines it answers that the person was
    // told were waiting. The log is told here what became of a wish for another nick, however late the answer is.
    private fun takeMail(): TakenMail {
        val waiting = mailroom.takeFor(badge.presence)
        badge.note(waiting)
        val sent = mutableListOf<String>()
        for (answer in waiting.filterIsInstance<ClubEvent.Answer>()) {
            when (answer) {
                is ClubEvent.Renamed -> log.renamed(answer)
                is ClubEvent.NickRefused -> log.renameRefused(answer)
                is ClubEvent.Welcome, is ClubEvent.JoinRefused -> continue // the answer to the join, to no line
                is ClubEvent.ColorChanged, ClubEvent.MessageSaid -> {} // nothing for the log
            }
            waitingLines.answered()?.let(sent::add)
        }
        return TakenMail(waiting, sent)
    }

    // Returns why the visit ends if the person asked to go.
    private fun carryOutHere(parsed: ParsedLine.Local): LeaveReason? {
        when (parsed) {
            is ParsedLine.Local.NickNotAllowed -> {
                log.renameNotAllowed(badge.profile.nick, parsed.wantedNick)
                screen.tell(LocalNotice.NickChangeNotAllowed)
            }
            ParsedLine.Local.AskWidth -> screen.askWidth()
            is ParsedLine.Local.SetWidth -> if (!screen.trySetWidth(parsed.columns)) screen.tell(parsed.usage)
            ParsedLine.Local.RlwrapOn -> screen.turnRlwrapOn()
            ParsedLine.Local.RlwrapOff -> screen.turnRlwrapOff()
            ParsedLine.Local.Help -> screen.tell(LocalNotice.Help(HELP_ENTRIES))
            ParsedLine.Local.Quit -> return LeaveReason.Quit
            is ParsedLine.Local.Refused -> screen.tell(parsed.notice)
        }
        return null
    }

    /** Brings the person what waits in their pigeonhole, while they may be typing. */
    fun bringNews() {
        val mail = takeMail()
        mail.sentLines.forEach { screen.showMeanwhile(LocalNotice.Sent(it)) }
        screen.show(mail.events)
    }

    /** Tells the person of each line that has waited long enough and hasn't been told. */
    fun tellWaiting() = waitingLines.takeToTell().forEach { screen.showMeanwhile(LocalNotice.Waiting(it)) }

    /** Writes [events] on the person's badge and shows them while the person may be typing. */
    fun show(events: List<ClubEvent>) {
        badge.note(events)
        screen.show(events)
    }

    /**
     * Ends the visit for [leaveReason], which is the last call: at a shutdown, and when the club is given up on, the
     * person is told, the latter with the lines that stay unconfirmed first; the log gets its line, and the
     * connection is closed at once, with exit status 0 after a quit.
     */
    fun end(leaveReason: LeaveReason) {
        tellEnd(leaveReason)
        log.left(leaveReason, badge.profile.nick)
        server.closeNow(client, exitStatus = EXIT_STATUS_OK.takeIf { leaveReason == LeaveReason.Quit })
    }

    // What the person is told as the visit ends: only a shutdown and a club that is lost, given up on or gone, are told.
    private fun tellEnd(leaveReason: LeaveReason) {
        when (leaveReason) {
            LeaveReason.Shutdown -> screen.end(LocalNotice.ShuttingDown)
            is LeaveReason.Dropped -> if (leaveReason.reason == DropReason.NO_ANSWER || leaveReason.reason == DropReason.NODE_LOST) {
                waitingLines.takeAll().forEach { screen.showMeanwhile(LocalNotice.NotConfirmed(it)) }
                screen.end(LocalNotice.ClubLost)
            }
            LeaveReason.Quit, is LeaveReason.Lost -> {}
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
