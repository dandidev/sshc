package io.github.dandidev.sshc.chat

private const val COMMAND_PREFIX = "/"
private const val LITERAL_SLASH_PREFIX = "//"
private const val ARGUMENT_SEPARATOR = ' '
private const val COMMAND_QUIT = "/quit"
private const val COMMAND_HELP = "/help"
private const val COMMAND_NICK = "/nick"
private const val COMMAND_COLOR = "/color"

/**
 * What a finished line asks the chat for.
 *
 * It separates reading a line from acting on it, so all the chat's commands are decided in one tested place.
 */
public sealed interface Command {
    public data object Quit : Command
    public data object Help : Command
    public data class Say(val text: String) : Command
    public data class Nick(val name: String) : Command
    public data class Color(val name: String) : Command

    /** A known command used wrongly; [text] shows how to use it. */
    public data class Usage(val text: String) : Command

    /** A line that starts like a command no one knows. */
    public data class Unknown(val command: String) : Command
}

/**
 * Says what a line asks the chat for.
 *
 * A line starting with "/" is always a command, so a typo can't leak to the chat. "//" sends a literal
 * leading slash. The terminal's own commands, `/width` and `/rlwrap`, never reach it.
 */
public object CommandParser {
    /** The command [line] asks for. */
    public fun parse(line: String): Command {
        if (!line.startsWith(COMMAND_PREFIX)) return Command.Say(line)
        if (line.startsWith(LITERAL_SLASH_PREFIX)) return Command.Say(line.removePrefix(COMMAND_PREFIX))

        val command = line.substringBefore(ARGUMENT_SEPARATOR)
        val argument = line.substringAfter(ARGUMENT_SEPARATOR, "").trim()
        return when (command) {
            COMMAND_QUIT -> Command.Quit
            COMMAND_HELP -> Command.Help
            COMMAND_NICK -> if (argument.isEmpty()) Command.Usage("$COMMAND_NICK <name>") else Command.Nick(argument)
            COMMAND_COLOR -> if (argument.isEmpty()) Command.Usage("$COMMAND_COLOR <name>") else Command.Color(argument)
            else -> Command.Unknown(command)
        }
    }
}
