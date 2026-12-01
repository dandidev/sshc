package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Renaming
import io.github.dandidev.sshc.screen.Notice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.visitlog.VisitLog

private const val RANDOM_COLOR = "random"

/**
 * What a line typed by one person, named by [fingerprint], means and does: it gives [chat] what changes it, tells
 * the person the replies and adjusts their [screen], and has the [log] told of each wish for another nick. Whatever
 * is random it decides with [pickColor]. Reactor thread only.
 */
internal class LineHandler(
    private val fingerprint: Fingerprint,
    private val chat: Chat,
    private val screen: Screen,
    private val log: VisitLog,
    private val pickColor: () -> NickColor,
) {
    /** Carries out what [line] asks for; returns false if the person asked to go with it, true if they stay. */
    fun handle(line: String): Boolean {
        when (val typed = parseLine(line)) {
            is ParsedLine.Message -> chat.apply(ChatCommand.Say(fingerprint, typed.text))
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

    // A new nick the whole room hears of, so only one that stays is answered. Someone not in the chat has no nick to
    // change, and nobody to tell.
    private fun changeNick(wantedNick: String) {
        when (val outcome = chat.apply(ChatCommand.ChangeNick(fingerprint, wantedNick))) {
            is Renaming -> {
                log.renamed(wantedNick, outcome)
                noticeOfRenamingOrNull(wantedNick, outcome)?.let { screen.tell(it) }
            }
            CommandOutcome.NotInChat -> {}
            is Admission, CommandOutcome.Applied, is CommandOutcome.ColorChanged ->
                error("a wish for another nick is answered with a renaming")
        }
    }

    private fun noticeOfRenamingOrNull(wantedNick: String, renaming: Renaming): Notice? = when (renaming) {
        is Renaming.Renamed -> null
        is Renaming.NickTaken -> Notice.NickChangeTaken(wantedNick)
        is Renaming.NickNotAllowed -> Notice.NickChangeNotAllowed(renaming.rules)
        is Renaming.Unchanged -> Notice.NickUnchanged(renaming.oldNick)
    }

    private fun changeColor(name: String) {
        val color = if (name.equals(RANDOM_COLOR, ignoreCase = true)) pickColor() else NickColor.namedOrNull(name)
        if (color == null) return screen.tell(Notice.UnknownColor(NickColor.entries.map { it.label }))
        val outcome = chat.apply(ChatCommand.ChangeColor(fingerprint, color))
        if (outcome is CommandOutcome.ColorChanged) screen.tell(Notice.ColorChanged(outcome.color))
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
