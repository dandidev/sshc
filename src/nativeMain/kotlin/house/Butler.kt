package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.command.HELP_ENTRIES
import io.github.dandidev.sshc.command.ParsedLine
import io.github.dandidev.sshc.command.UserCommand
import io.github.dandidev.sshc.command.parseLine
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.visitlog.VisitLog

/**
 * The personal servant of one person, one for each visit: [parseLine] has said what a line they typed asks for, and
 * this carries it out. What changes the club goes with their [badge], and the butler brings back the club's answer, to
 * the person's [screen] before the prompt and to the [log] for a wish for another nick; anything else is done here, or
 * the person is told why not. Whatever is random it decides with [pickColor]. Reactor thread only.
 */
internal class Butler(
    private val badge: Badge,
    private val screen: Screen,
    private val log: VisitLog,
    private val pickColor: () -> NickColor,
) {
    /** Carries out what [line] asks for; returns false if the person asked to go with it, true if they stay. */
    fun handle(line: String): Boolean = when (val parsed = parseLine(line)) {
        is ParsedLine.ForClub -> {
            badge.send(commandOf(parsed))
            bringAnswers()
            true
        }
        is ParsedLine.Local -> carryOut(parsed)
    }

    // The command, for the presence the badge gives it.
    private fun commandOf(parsed: ParsedLine.ForClub): (Presence) -> ClubCommand = when (parsed) {
        is ParsedLine.ForClub.Message -> { presence -> ClubCommand.Say(presence, parsed.text) }
        is ParsedLine.ForClub.ChangeNick -> { presence -> ClubCommand.ChangeNick(presence, parsed.nick) }
        is ParsedLine.ForClub.ChangeColor -> { presence -> ClubCommand.ChangeColor(presence, parsed.color) }
        ParsedLine.ForClub.RandomColor -> pickColor().let { color -> { presence -> ClubCommand.ChangeColor(presence, color) } }
    }

    // The club answers at once, so its answer is shown under the line, before its prompt, and the log is told what
    // became of a wish for another nick.
    private fun bringAnswers() {
        val answers = badge.takeAnswers()
        for (answer in answers.filterIsInstance<ClubEvent.Answer>()) {
            when (answer) {
                is ClubEvent.Renamed -> log.renamed(answer)
                is ClubEvent.NickRefused -> log.renameRefused(answer)
                is ClubEvent.Welcome, is ClubEvent.JoinRefused, is ClubEvent.ColorChanged -> {} // no wish for a nick
            }
        }
        screen.reply(answers)
    }

    // Returns false if the person asked to go.
    private fun carryOut(parsed: ParsedLine.Local): Boolean {
        when (parsed) {
            is ParsedLine.Local.NickNotAllowed -> {
                log.renameNotAllowed(badge.profile.nick, parsed.wantedNick)
                screen.tell(LocalNotice.NickChangeNotAllowed)
            }
            ParsedLine.Local.AskWidth -> screen.askWidth()
            is ParsedLine.Local.SetWidth -> if (!screen.trySetWidth(parsed.columns)) screen.tell(UserCommand.WIDTH.usage())
            ParsedLine.Local.RlwrapOn -> screen.turnRlwrapOn()
            ParsedLine.Local.RlwrapOff -> screen.turnRlwrapOff()
            ParsedLine.Local.Help -> screen.tell(LocalNotice.Help(HELP_ENTRIES))
            ParsedLine.Local.Quit -> return false
            is ParsedLine.Local.Refused -> screen.tell(parsed.notice)
        }
        return true
    }
}
