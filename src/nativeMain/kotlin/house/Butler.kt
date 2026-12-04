package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.command.HELP_ENTRIES
import io.github.dandidev.sshc.command.ParsedLine
import io.github.dandidev.sshc.command.parseLine
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog

/**
 * The personal servant of one person, one for each visit, who brings them all the club says: what waits in their
 * pigeonhole in the [mailroom] goes onto their [badge] and to their [screen]. [parseLine] has said what a line they
 * typed asks for, and this carries it out: what changes the club it takes to the mailroom under the presence on the
 * badge, and it brings back the answer, to the screen before the prompt and to the [log] for a wish for another nick.
 * Anything else is done here, or the person is told why not. Whatever is random it decides with [pickColor]. Reactor
 * thread only.
 */
internal class Butler(
    private val badge: Badge,
    private val mailroom: Mailroom,
    private val screen: Screen,
    private val log: VisitLog,
    private val pickColor: () -> NickColor,
) {
    /** Carries out what [line] asks for, and returns why the visit ends if the person asked to go with it, or null. */
    fun handle(line: String): LeaveReason? = when (val parsed = parseLine(line)) {
        is ParsedLine.ForClub -> {
            mailroom.send(commandOf(parsed))
            bringAnswers()
            null
        }
        is ParsedLine.Local -> carryOut(parsed)
    }

    /** Brings the person what waits in their pigeonhole, while they may be typing. */
    fun bringNews() = show(mailroom.takeFor(badge.presence))

    /** Writes [events] on the person's badge and shows them while the person may be typing. */
    fun show(events: List<ClubEvent>) {
        badge.note(events)
        screen.show(events)
    }

    // The command, under the presence on the badge.
    private fun commandOf(parsed: ParsedLine.ForClub): ClubCommand = when (parsed) {
        is ParsedLine.ForClub.Message -> ClubCommand.Say(badge.presence, parsed.text)
        is ParsedLine.ForClub.ChangeNick -> ClubCommand.ChangeNick(badge.presence, parsed.nick)
        is ParsedLine.ForClub.ChangeColor -> ClubCommand.ChangeColor(badge.presence, parsed.color)
        ParsedLine.ForClub.RandomColor -> ClubCommand.ChangeColor(badge.presence, pickColor())
    }

    // The club answers at once, so its answer is shown under the line, before its prompt, and the log is told what
    // became of a wish for another nick. What waited in the person's pigeonhole can hold news of the room too, which
    // came in the same round before the line; it is shown with the answer, in the order it came.
    private fun bringAnswers() {
        val waiting = mailroom.takeFor(badge.presence)
        badge.note(waiting)
        for (answer in waiting.filterIsInstance<ClubEvent.Answer>()) {
            when (answer) {
                is ClubEvent.Renamed -> log.renamed(answer)
                is ClubEvent.NickRefused -> log.renameRefused(answer)
                is ClubEvent.Welcome, is ClubEvent.JoinRefused, is ClubEvent.ColorChanged -> {} // no wish for a nick
            }
        }
        screen.reply(waiting)
    }

    // Returns why the visit ends if the person asked to go.
    private fun carryOut(parsed: ParsedLine.Local): LeaveReason? {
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
}
