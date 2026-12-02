package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.chat.Nick
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.screen.HelpEntry
import io.github.dandidev.sshc.screen.Notice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.text.Text

private const val COMMAND_PREFIX = "/"
private const val LITERAL_SLASH_PREFIX = "//"
private const val ARGUMENT_SEPARATOR = ' '
private const val RANDOM_COLOR = "random"
private const val RLWRAP_ON = "on"
private const val RLWRAP_OFF = "off"

/**
 * The commands a user can type, one entry each with all that is known of how it is typed and of what its argument
 * may be; what it does is [LineHandler]'s. [entries] is the complete list that `/help` and [parseLine] use.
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
            return Nick.ofOrNull(wanted, Screen.NOTICE_MARK)?.let(ParsedLine::ChangeNick) ?: ParsedLine.NickNotAllowed(wanted)
        }
    },
    COLOR("/color", "<name>", "change your color (/color $RANDOM_COLOR picks one)", needsArgument = true) {
        override fun parse(argument: String): ParsedLine {
            if (argument.equals(RANDOM_COLOR, ignoreCase = true)) return ParsedLine.RandomColor
            val color = NickColor.namedOrNull(argument) ?: return ParsedLine.Refused(Notice.UnknownColor(NickColor.entries.map { it.label }))
            return ParsedLine.ChangeColor(color)
        }
    },
    QUIT("/quit", "", "leave (or Ctrl-C, Ctrl-D)", needsArgument = false) {
        override fun parse(argument: String): ParsedLine = ParsedLine.Quit
    },
    HELP("/help", "", help = null, needsArgument = false) {
        override fun parse(argument: String): ParsedLine = ParsedLine.Help
    },
    WIDTH("/width", "[columns]", "wrap messages at that width; alone, ask your terminal", needsArgument = false) {
        // Whether the number is a width the terminal can take is the terminal's to say.
        override fun parse(argument: String): ParsedLine {
            if (argument.isEmpty()) return ParsedLine.AskWidth
            return argument.toIntOrNull()?.let(ParsedLine::SetWidth) ?: ParsedLine.Refused(usage())
        }
    },
    RLWRAP("/rlwrap", "$RLWRAP_ON|$RLWRAP_OFF", "on if you joined with rlwrap -A ssh -T -p <port> <name>@<host>", needsArgument = true) {
        override fun parse(argument: String): ParsedLine = when (argument.lowercase()) {
            RLWRAP_ON -> ParsedLine.RlwrapOn
            RLWRAP_OFF -> ParsedLine.RlwrapOff
            else -> ParsedLine.Refused(usage())
        }
    },
    ;

    /** The word with its arguments, as it is typed. */
    val syntax: String get() = "$word $arguments".trim()

    /** Returns the notice that tells how to use the command. */
    fun usage(): Notice = Notice.Usage(syntax)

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
 * nothing; a line that asks for nothing that can be done is [Refused] with what the person is to be told.
 */
internal sealed interface ParsedLine {
    /** Text for the room. */
    data class Message(val text: String) : ParsedLine

    /** A wish to be called [nick]. */
    data class ChangeNick(val nick: Nick) : ParsedLine

    /** A wish for [wantedNick], which is no nick as it is; kept apart from [Refused], as it is logged. */
    data class NickNotAllowed(val wantedNick: Text) : ParsedLine

    /** A wish for the color [color]. */
    data class ChangeColor(val color: NickColor) : ParsedLine

    /** A wish for a color picked at random. */
    data object RandomColor : ParsedLine

    /** A wish to ask the terminal for its width. */
    data object AskWidth : ParsedLine

    /** A wish to wrap at [columns]. */
    data class SetWidth(val columns: Int) : ParsedLine

    /** A wish to write as `rlwrap` needs. */
    data object RlwrapOn : ParsedLine

    /** A wish to write above the typed line again. */
    data object RlwrapOff : ParsedLine

    /** A wish for the list of commands. */
    data object Help : ParsedLine

    /** A wish to go. */
    data object Quit : ParsedLine

    /** A line that asks for nothing that can be done, answered with [notice]; it never reaches the room, so a typo can't leak. */
    data class Refused(val notice: Notice) : ParsedLine
}

/** Returns what [line] asks for; "//" sends a literal leading slash. */
internal fun parseLine(line: String): ParsedLine {
    if (!line.startsWith(COMMAND_PREFIX)) return ParsedLine.Message(line)
    if (line.startsWith(LITERAL_SLASH_PREFIX)) return ParsedLine.Message(line.removePrefix(COMMAND_PREFIX))
    val word = line.substringBefore(ARGUMENT_SEPARATOR)
    val argument = line.substringAfter(ARGUMENT_SEPARATOR, "").trim()
    val command = UserCommand.entries.firstOrNull { it.word == word } ?: return ParsedLine.Refused(Notice.UnknownCommand(word))
    if (command.needsArgument && argument.isEmpty()) return ParsedLine.Refused(command.usage())
    return command.parse(argument)
}
