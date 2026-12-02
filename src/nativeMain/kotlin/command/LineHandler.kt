package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.Nick
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.screen.Notice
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
    fun handle(line: String): Boolean {
        when (val parsed = parseLine(line)) {
            is ParsedLine.Message -> chat.apply(ChatCommand.Say(presence, parsed.text))
            is ParsedLine.ChangeNick -> chat.apply(ChatCommand.ChangeNick(presence, parsed.nick))
            is ParsedLine.NickNotAllowed -> {
                log.renameNotAllowed(nick(), parsed.wantedNick)
                screen.tell(Notice.NickChangeNotAllowed(Nick.rules(Screen.NOTICE_MARK)))
            }
            is ParsedLine.ChangeColor -> chat.apply(ChatCommand.ChangeColor(presence, parsed.color))
            ParsedLine.RandomColor -> chat.apply(ChatCommand.ChangeColor(presence, pickColor()))
            ParsedLine.AskWidth -> screen.askWidth()
            is ParsedLine.SetWidth -> if (!screen.trySetWidth(parsed.columns)) screen.tell(UserCommand.WIDTH.usage())
            ParsedLine.RlwrapOn -> screen.turnRlwrapOn()
            ParsedLine.RlwrapOff -> screen.turnRlwrapOff()
            ParsedLine.Help -> screen.tell(Notice.Help(HELP_ENTRIES))
            ParsedLine.Quit -> return false
            is ParsedLine.Refused -> screen.tell(parsed.notice)
        }
        return true
    }
}
