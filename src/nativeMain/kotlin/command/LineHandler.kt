package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.visitlog.VisitLog

/**
 * What a line typed by one person, stayed as [presence], does: [parseLine] has said what it asks for, and this carries
 * it out, giving [chat] what changes it and adjusting the person's [screen], or telling them why nothing is done. A
 * wish for a name that is no nick is answered here and told to the [log] with the person's [nick]; what the chat
 * answers is not its to tell. Whatever is random it decides with [pickColor]. Reactor thread only.
 */
internal class LineHandler(
    private val presence: Presence,
    private val chat: Chat,
    private val screen: Screen,
    private val log: VisitLog,
    private val nick: () -> String,
    private val pickColor: () -> NickColor,
) {
    /** Carries out what [line] asks for; returns false if the person asked to go with it, true if they stay. */
    fun handle(line: String): Boolean = when (val parsed = parseLine(line)) {
        is ParsedLine.ForChat -> {
            chat.apply(commandOf(parsed))
            true
        }
        is ParsedLine.Local -> carryOut(parsed)
    }

    private fun commandOf(parsed: ParsedLine.ForChat): ChatCommand = when (parsed) {
        is ParsedLine.ForChat.Message -> ChatCommand.Say(presence, parsed.text)
        is ParsedLine.ForChat.ChangeNick -> ChatCommand.ChangeNick(presence, parsed.nick)
        is ParsedLine.ForChat.ChangeColor -> ChatCommand.ChangeColor(presence, parsed.color)
        ParsedLine.ForChat.RandomColor -> ChatCommand.ChangeColor(presence, pickColor())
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
