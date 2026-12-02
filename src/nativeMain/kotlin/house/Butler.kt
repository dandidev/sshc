package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubCommand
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
 * this carries it out, sending what changes the club with their [badge] and adjusting the person's [screen], or telling them why nothing is done. A
 * wish for a name that is no nick is answered here and told to the [log] with the person's [nick]; what the club
 * answers is not its to tell. Whatever is random it decides with [pickColor]. Reactor thread only.
 */
internal class Butler(
    private val badge: Badge,
    private val screen: Screen,
    private val log: VisitLog,
    private val nick: () -> String,
    private val pickColor: () -> NickColor,
) {
    /** Carries out what [line] asks for; returns false if the person asked to go with it, true if they stay. */
    fun handle(line: String): Boolean = when (val parsed = parseLine(line)) {
        is ParsedLine.ForClub -> {
            badge.send(commandOf(parsed))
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

    // Returns false if the person asked to go.
    private fun carryOut(parsed: ParsedLine.Local): Boolean {
        when (parsed) {
            is ParsedLine.Local.NickNotAllowed -> {
                log.renameNotAllowed(nick(), parsed.wantedNick)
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
