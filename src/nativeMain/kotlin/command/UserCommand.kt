package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.screen.HelpEntry
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.text.Text

private const val COMMAND_PREFIX = "/"
private const val LITERAL_SLASH_PREFIX = "//"
private const val ARGUMENT_SEPARATOR = ' '
private const val RANDOM_COLOR = "random"
private const val RLWRAP_ON = "on"
private const val RLWRAP_OFF = "off"

/**
 * The commands a user can type, one entry each with all that is known of how it is typed and of what its argument
 * may be; what it does is the butler's, in the package house. [entries] is the complete list that `/help` and [parseLine] use.
 */
internal enum class UserCommand(
    val word: String,
    val arguments: String,
    val help: String?,
    val needsArgument: Boolean,
) {
    NICK("/nick", "<name>", "change your name", needsArgument = true) {
        // Trimmed already, so a space at either end can't be what refuses it.
        override fun parse(argument: String): ParsedLine {
            val wanted = Text.of(argument)
            return nickOrNull(wanted)?.let(ParsedLine.ForClub::ChangeNick) ?: ParsedLine.Local.NickNotAllowed(wanted)
        }
    },
    COLOR("/color", "<name>", "change your color (/color $RANDOM_COLOR picks one)", needsArgument = true) {
        override fun parse(argument: String): ParsedLine {
            if (argument.equals(RANDOM_COLOR, ignoreCase = true)) return ParsedLine.ForClub.RandomColor
            val color = NickColor.namedOrNull(argument) ?: return ParsedLine.Local.Refused(LocalNotice.UnknownColor(NickColor.entries.map { it.label }))
            return ParsedLine.ForClub.ChangeColor(color)
        }
    },
    QUIT("/quit", "", "leave (or Ctrl-C, Ctrl-D)", needsArgument = false) {
        override fun parse(argument: String): ParsedLine = ParsedLine.Local.Quit
    },
    HELP("/help", "", help = null, needsArgument = false) {
        override fun parse(argument: String): ParsedLine = ParsedLine.Local.Help
    },
    WIDTH("/width", "[columns]", "wrap messages at that width; alone, ask your terminal", needsArgument = false) {
        // Whether the number is a width the terminal can take is the terminal's to say.
        override fun parse(argument: String): ParsedLine {
            if (argument.isEmpty()) return ParsedLine.Local.AskWidth
            return argument.toIntOrNull()?.let { ParsedLine.Local.SetWidth(it, usage()) } ?: ParsedLine.Local.Refused(usage())
        }
    },
    RLWRAP("/rlwrap", "$RLWRAP_ON|$RLWRAP_OFF", "on if you joined with rlwrap -A ssh -T -p <port> <name>@<host>", needsArgument = true) {
        override fun parse(argument: String): ParsedLine = when (argument.lowercase()) {
            RLWRAP_ON -> ParsedLine.Local.RlwrapOn
            RLWRAP_OFF -> ParsedLine.Local.RlwrapOff
            else -> ParsedLine.Local.Refused(usage())
        }
    },
    ;

    /** The word with its arguments, as it is typed. */
    val syntax: String get() = "$word $arguments".trim()

    /** Returns the notice that tells how to use the command. */
    fun usage(): LocalNotice = LocalNotice.Usage(syntax)

    /** Returns what the command typed with [argument], trimmed and not missing if it is needed, asks for. */
    abstract fun parse(argument: String): ParsedLine
}

// What /help shows besides the commands: keys and forms that aren't commands.
private val HELP_EXTRAS = listOf(
    HelpEntry("Ctrl-R", "show again what you are typing"),
    HelpEntry("//text", "send text starting with a slash"),
)

/** What `/help` lists: every command of [UserCommand] that has a help text, then the keys and forms besides them. */
internal val HELP_ENTRIES: List<HelpEntry> =
    UserCommand.entries.mapNotNull { command -> command.help?.let { HelpEntry(command.syntax, it) } } + HELP_EXTRAS

/**
 * What a typed line asks for, each argument already the value it stands for, so that whoever carries it out checks
 * nothing. It is either [ForClub], what changes the club and every node will one day agree on, or [Local], what this
 * node answers for this connection alone; a line that asks for nothing that can be done is [Local.Refused].
 */
internal sealed interface ParsedLine {
    /** What goes to the club as a command. */
    sealed interface ForClub : ParsedLine {
        /** Text for the room. */
        data class Message(val text: String) : ForClub

        /** A wish to be called [nick]. */
        data class ChangeNick(val nick: Nick) : ForClub

        /** A wish for the color [color]. */
        data class ChangeColor(val color: NickColor) : ForClub

        /** A wish for a color picked at random, which is picked before it goes to the club. */
        data object RandomColor : ForClub
    }

    /** What is answered here, for this connection, and never reaches the club. */
    sealed interface Local : ParsedLine {
        /** A wish for [wantedNick], which is no nick as it is; kept apart from [Refused], as it is logged. */
        data class NickNotAllowed(val wantedNick: Text) : Local

        /** A wish to ask the terminal for its width. */
        data object AskWidth : Local

        /** A wish to wrap at [columns], with the [usage] to tell if the terminal can't take that width. */
        data class SetWidth(val columns: Int, val usage: LocalNotice) : Local

        /** A wish to write as `rlwrap` needs. */
        data object RlwrapOn : Local

        /** A wish to write above the typed line again. */
        data object RlwrapOff : Local

        /** A wish for the list of commands. */
        data object Help : Local

        /** A wish to go. */
        data object Quit : Local

        /** A line that asks for nothing that can be done, answered with [notice]; it never reaches the room, so a typo can't leak. */
        data class Refused(val notice: LocalNotice) : Local
    }
}

/** Returns what [line] asks for; "//" sends a literal leading slash. */
internal fun parseLine(line: String): ParsedLine {
    if (!line.startsWith(COMMAND_PREFIX)) return ParsedLine.ForClub.Message(line)
    if (line.startsWith(LITERAL_SLASH_PREFIX)) return ParsedLine.ForClub.Message(line.removePrefix(COMMAND_PREFIX))
    val word = line.substringBefore(ARGUMENT_SEPARATOR)
    val argument = line.substringAfter(ARGUMENT_SEPARATOR, "").trim()
    val command = UserCommand.entries.firstOrNull { it.word == word } ?: return ParsedLine.Local.Refused(LocalNotice.UnknownCommand(word))
    if (command.needsArgument && argument.isEmpty()) return ParsedLine.Local.Refused(command.usage())
    return command.parse(argument)
}
