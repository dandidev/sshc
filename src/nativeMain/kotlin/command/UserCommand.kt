package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.screen.HelpEntry
import io.github.dandidev.sshc.screen.Notice

private const val COMMAND_PREFIX = "/"
private const val LITERAL_SLASH_PREFIX = "//"
private const val ARGUMENT_SEPARATOR = ' '

/** The argument that switches `/rlwrap` on. */
internal const val RLWRAP_ON = "on"

/** The argument that switches `/rlwrap` off. */
internal const val RLWRAP_OFF = "off"

/**
 * The commands a user can type, one entry each with all that is known of how it is typed; what it does is
 * [LineHandler]'s. [entries] is the complete list that `/help` and [parseLine] use.
 */
internal enum class UserCommand(
    val word: String,
    val arguments: String,
    val help: String?,
    val needsArgument: Boolean,
    /** Whether the visit ends once the command is carried out. */
    val endsVisit: Boolean = false,
) {
    NICK("/nick", "<name>", "change your name", needsArgument = true),
    COLOR("/color", "<name>", "change your color (/color random picks one)", needsArgument = true),
    QUIT("/quit", "", "leave (or Ctrl-C, Ctrl-D)", needsArgument = false, endsVisit = true),
    HELP("/help", "", help = null, needsArgument = false),
    WIDTH("/width", "[columns]", "wrap messages at that width; alone, ask your terminal", needsArgument = false),
    RLWRAP("/rlwrap", "$RLWRAP_ON|$RLWRAP_OFF", "on if you joined with rlwrap -A ssh -T -p <port> <name>@<host>", needsArgument = true),
    ;

    /** The word with its arguments, as it is typed. */
    val syntax: String get() = "$word $arguments".trim()

    /** Returns the notice that tells how to use the command. */
    fun usage(): Notice = Notice.Usage(syntax)
}

// What /help shows besides the commands: keys and forms that aren't commands.
private val HELP_EXTRAS = listOf(
    HelpEntry("Ctrl-R", "show again what you are typing"),
    HelpEntry("//text", "send text starting with a slash"),
)

/** What `/help` lists: every command of [UserCommand] that has a help text, then the keys and forms besides them. */
internal val HELP_ENTRIES: List<HelpEntry> =
    UserCommand.entries.mapNotNull { command -> command.help?.let { HelpEntry(command.syntax, it) } } + HELP_EXTRAS

/** What a typed line is: a message for the room, a command with its argument, or a misused or unknown command. */
internal sealed interface ParsedLine {
    /** Text for the room. */
    data class Message(val text: String) : ParsedLine

    /** A known [command] with its [argument], trimmed. */
    data class Command(val command: UserCommand, val argument: String) : ParsedLine

    /** A known [command] without the argument it needs. */
    data class Misused(val command: UserCommand) : ParsedLine

    /** A line that starts like a command no one knows; it never reaches the room, so a typo can't leak. */
    data class Unknown(val word: String) : ParsedLine
}

/** Returns what [line] is; "//" sends a literal leading slash. */
internal fun parseLine(line: String): ParsedLine {
    if (!line.startsWith(COMMAND_PREFIX)) return ParsedLine.Message(line)
    if (line.startsWith(LITERAL_SLASH_PREFIX)) return ParsedLine.Message(line.removePrefix(COMMAND_PREFIX))
    val word = line.substringBefore(ARGUMENT_SEPARATOR)
    val argument = line.substringAfter(ARGUMENT_SEPARATOR, "").trim()
    val command = UserCommand.entries.firstOrNull { it.word == word } ?: return ParsedLine.Unknown(word)
    return commandOf(command, argument)
}

private fun commandOf(command: UserCommand, argument: String): ParsedLine =
    if (command.needsArgument && argument.isEmpty()) ParsedLine.Misused(command) else ParsedLine.Command(command, argument)
