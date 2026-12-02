package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.Nick
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.screen.Notice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.text.Text
import io.github.dandidev.sshc.visitlog.VisitLog

private const val RANDOM_COLOR = "random"

/**
 * What a line typed by one person, stayed as [presence], means and does: it gives [chat] what changes it, tells
 * the person the replies of its own and adjusts their [screen]. What the chat answers is not its to tell. Whatever is
 * random it decides with [pickColor]. Reactor thread only.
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
        when (val typed = parseLine(line)) {
            is ParsedLine.Message -> chat.apply(ChatCommand.Say(presence, typed.text))
            is ParsedLine.Command -> {
                run(typed.command, typed.argument)
                return !typed.command.endsVisit
            }
            is ParsedLine.Misused -> screen.tell(typed.command.usage())
            is ParsedLine.Unknown -> screen.tell(Notice.UnknownCommand(typed.word))
        }
        return true
    }

    private fun run(command: UserCommand, argument: String) {
        when (command) {
            UserCommand.NICK -> changeNick(argument)
            UserCommand.COLOR -> changeColor(argument)
            UserCommand.QUIT -> {} // all it does is end the visit
            UserCommand.HELP -> screen.tell(Notice.Help(HELP_ENTRIES))
            UserCommand.WIDTH -> setWidth(argument)
            UserCommand.RLWRAP -> turnRlwrap(argument)
        }
    }

    // A name that is no nick needs no one else to be refused; what comes of any other wish is the chat's answer.
    private fun changeNick(wantedNick: String) {
        val text = Text.of(wantedNick)
        val nick = Nick.ofOrNull(text, Screen.NOTICE_MARK)
        if (nick == null) {
            log.renameNotAllowed(this.nick(), text)
            return screen.tell(Notice.NickChangeNotAllowed(Nick.rules(Screen.NOTICE_MARK)))
        }
        chat.apply(ChatCommand.ChangeNick(presence, nick))
    }

    private fun changeColor(name: String) {
        val color = if (name.equals(RANDOM_COLOR, ignoreCase = true)) pickColor() else NickColor.namedOrNull(name)
        if (color == null) return screen.tell(Notice.UnknownColor(NickColor.entries.map { it.label }))
        chat.apply(ChatCommand.ChangeColor(presence, color))
    }

    private fun setWidth(argument: String) {
        if (argument.isEmpty()) return screen.askWidth()
        val columns = argument.toIntOrNull()
        if (columns == null || !screen.trySetWidth(columns)) screen.tell(UserCommand.WIDTH.usage())
    }

    private fun turnRlwrap(argument: String) {
        when (argument.lowercase()) {
            RLWRAP_ON -> screen.turnRlwrapOn()
            RLWRAP_OFF -> screen.turnRlwrapOff()
            else -> screen.tell(UserCommand.RLWRAP.usage())
        }
    }
}
