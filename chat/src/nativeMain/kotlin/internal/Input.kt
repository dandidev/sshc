package io.github.dandidev.sshc.chat.internal

private const val COMMAND_PREFIX = "/"
private const val LITERAL_SLASH_PREFIX = "//"
private const val ARGUMENT_SEPARATOR = ' '
private const val COMMAND_QUIT = "/quit"
private const val COMMAND_HELP = "/help"
private const val COMMAND_NICK = "/nick"
private const val COMMAND_COLOR = "/color"

/**
 * What a finished input line asks for.
 *
 * It separates reading a line from acting on it, so all commands are decided in one tested place.
 */
internal sealed interface ParsedLine {
    data object Quit : ParsedLine
    data object Help : ParsedLine
    data class Say(val text: String) : ParsedLine
    data class Nick(val name: String) : ParsedLine
    data class Color(val name: String) : ParsedLine
    data class Usage(val text: String) : ParsedLine
    data class Unknown(val command: String) : ParsedLine
}

/**
 * A line starting with "/" is always a command, so a typo can't leak to the chat.
 * "//" sends a literal leading slash. The terminal's own commands, `/width` and `/rlwrap`, never reach it.
 */
internal fun parseLine(line: String): ParsedLine {
    if (!line.startsWith(COMMAND_PREFIX)) return ParsedLine.Say(line)
    if (line.startsWith(LITERAL_SLASH_PREFIX)) return ParsedLine.Say(line.removePrefix(COMMAND_PREFIX))

    val command = line.substringBefore(ARGUMENT_SEPARATOR)
    val argument = line.substringAfter(ARGUMENT_SEPARATOR, "").trim()
    return when (command) {
        COMMAND_QUIT -> ParsedLine.Quit
        COMMAND_HELP -> ParsedLine.Help
        COMMAND_NICK -> if (argument.isEmpty()) ParsedLine.Usage("$COMMAND_NICK <name>") else ParsedLine.Nick(argument)
        COMMAND_COLOR -> if (argument.isEmpty()) ParsedLine.Usage("$COMMAND_COLOR <name>") else ParsedLine.Color(argument)
        else -> ParsedLine.Unknown(command)
    }
}
