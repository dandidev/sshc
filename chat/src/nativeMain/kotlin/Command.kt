package io.github.dandidev.sshc.chat

private const val COMMAND_PREFIX = "/"
private const val LITERAL_SLASH_PREFIX = "//"
private const val ARGUMENT_SEPARATOR = ' '
private const val COMMAND_QUIT = "/quit"
private const val COMMAND_HELP = "/help"
private const val COMMAND_NICK = "/nick"
private const val COMMAND_COLOR = "/color"

/** What a finished line asks the chat for. */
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
 * The parser of chat commands. A line starting with "/" is always a command, so a typo can't leak to the chat;
 * "//" sends a literal slash.
 */
public object CommandParser {
    /** Returns the command [line] asks for; `/width` and `/rlwrap` never get here, as the terminal takes them. */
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
