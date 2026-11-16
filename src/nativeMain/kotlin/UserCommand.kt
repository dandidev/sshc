package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.terminal.Terminal

private const val COMMAND_PREFIX = "/"
private const val LITERAL_SLASH_PREFIX = "//"

private const val ROOM_NAME_PREFIX = "#"

/** The name of the room everyone starts in, as a person types it after `/go`. */
internal const val MAIN_ROOM_NAME = "${ROOM_NAME_PREFIX}main"

/** What starts a line written to one person only, as in `@bob szia`. */
internal const val PRIVATE_PREFIX = "@"
private const val ARGUMENT_SEPARATOR = ' '
private const val RLWRAP_ON = "on"
private const val RLWRAP_OFF = "off"

/** Everything a command may act on during one visit; what changes the chat is proposed, with [pickColor] for chance. */
internal class CommandContext(
    val user: User,
    val terminal: Terminal,
    val propose: (ChatCommand) -> Unit,
    val pickColor: () -> NickColor,
    val write: (Notice) -> Unit,
    val requestQuit: () -> Unit,
)

/**
 * The commands a user can type, one entry each with all that is known about it, so that a new command is one
 * new entry. [entries] is the complete list that `/help` and [parseLine] use.
 */
internal enum class UserCommand(
    val word: String,
    val arguments: String,
    val help: String?,
    val needsArgument: Boolean,
    val countsAsMessage: Boolean,
) {
    NICK("/nick", "<name>", "change your name", needsArgument = true, countsAsMessage = true) {
        override fun run(argument: String, context: CommandContext) =
            context.propose(ChatCommand.ChangeNick(context.user.fingerprint, argument))
    },
    COLOR("/color", "<name>", "change your color (/color random picks one)", needsArgument = true, countsAsMessage = true) {
        override fun run(argument: String, context: CommandContext) =
            context.propose(ChatCommand.ChangeColor(context.user.fingerprint, argument, context.pickColor()))
    },
    MSG("/msg", "<nick> <text>", "write to one person only (or @nick <text>)", needsArgument = true, countsAsMessage = true) {
        override fun run(argument: String, context: CommandContext) {
            val nick = argument.substringBefore(ARGUMENT_SEPARATOR)
            val text = argument.substringAfter(ARGUMENT_SEPARATOR, "").trim()
            if (text.isEmpty()) return context.write(usage())
            context.propose(ChatCommand.SayTo(context.user.fingerprint, nick, text))
        }
    },
    GO("/go", "$MAIN_ROOM_NAME|@<nick>", "go to $MAIN_ROOM_NAME or to your private room with someone", needsArgument = true, countsAsMessage = true) {
        override fun run(argument: String, context: CommandContext) {
            if (argument.equals(MAIN_ROOM_NAME, ignoreCase = true)) return context.propose(ChatCommand.GoToMain(context.user.fingerprint))
            val nick = privateNickOrNull(argument) ?: return context.write(usage())
            context.propose(ChatCommand.GoToPrivate(context.user.fingerprint, nick))
        }
    },
    LEAVE("/leave", "@<nick>", "leave your private room with someone", needsArgument = true, countsAsMessage = true) {
        override fun run(argument: String, context: CommandContext) {
            val nick = privateNickOrNull(argument) ?: return context.write(usage())
            context.propose(ChatCommand.LeaveRoom(context.user.fingerprint, nick))
        }
    },
    DELETE("/delete", "@<nick>", "delete your private room with someone, for both", needsArgument = true, countsAsMessage = true) {
        override fun run(argument: String, context: CommandContext) {
            val nick = privateNickOrNull(argument) ?: return context.write(usage())
            context.propose(ChatCommand.DeleteRoom(context.user.fingerprint, nick))
        }
    },
    ROOMS("/rooms", "", "list your rooms", needsArgument = false, countsAsMessage = false) {
        override fun run(argument: String, context: CommandContext) = context.propose(ChatCommand.ListRooms(context.user.fingerprint))
    },
    QUIT("/quit", "", "leave (or Ctrl-C, Ctrl-D)", needsArgument = false, countsAsMessage = false) {
        override fun run(argument: String, context: CommandContext) = context.requestQuit()
    },
    HELP("/help", "", help = null, needsArgument = false, countsAsMessage = false) {
        override fun run(argument: String, context: CommandContext) = context.write(Notice.Help)
    },
    WIDTH("/width", "[columns]", "wrap messages at that width; alone, ask your terminal", needsArgument = false, countsAsMessage = false) {
        override fun run(argument: String, context: CommandContext) {
            if (argument.isEmpty()) return context.terminal.askWidth()
            val columns = argument.toIntOrNull()
            if (columns == null || !context.terminal.trySetWidth(columns)) context.write(usage())
        }
    },
    RLWRAP("/rlwrap", "$RLWRAP_ON|$RLWRAP_OFF", "on if you joined with rlwrap -A ssh -T -p <port> <name>@<host>", needsArgument = true, countsAsMessage = false) {
        override fun run(argument: String, context: CommandContext) = when (argument.lowercase()) {
            RLWRAP_ON -> context.terminal.turnRlwrapOn()
            RLWRAP_OFF -> context.terminal.turnRlwrapOff()
            else -> context.write(usage())
        }
    },
    ;

    /** Carries out the command with the [argument] after its word, already trimmed. */
    abstract fun run(argument: String, context: CommandContext)

    /** Returns the notice that tells how to use the command. */
    fun usage(): Notice = Notice.Usage("$word $arguments".trim())
}

// The nick a private room is named by in [argument], as in `@bob` or `bob`; null if it names another room, or none.
private fun privateNickOrNull(argument: String): String? {
    val nick = argument.removePrefix(PRIVATE_PREFIX).trim()
    return if (argument.startsWith(ROOM_NAME_PREFIX) || nick.isEmpty()) null else nick
}

/** What a typed line is: a message for the room, a command with its argument, or a misused or unknown command. */
internal sealed interface TypedLine {
    /** Text for the room. */
    data class Message(val text: String) : TypedLine

    /** A known [command] with its [argument], trimmed. */
    data class Command(val command: UserCommand, val argument: String) : TypedLine

    /** A known [command] without the argument it needs. */
    data class Misused(val command: UserCommand) : TypedLine

    /** A line that starts like a command no one knows; it never reaches the room, so a typo can't leak. */
    data class Unknown(val word: String) : TypedLine
}

/** Returns what [line] is; "//" sends a literal leading slash, and "@nick text" is the same as `/msg nick text`. */
internal fun parseLine(line: String): TypedLine {
    if (line.startsWith(PRIVATE_PREFIX)) return commandOf(UserCommand.MSG, line.removePrefix(PRIVATE_PREFIX).trim())
    if (!line.startsWith(COMMAND_PREFIX)) return TypedLine.Message(line)
    if (line.startsWith(LITERAL_SLASH_PREFIX)) return TypedLine.Message(line.removePrefix(COMMAND_PREFIX))
    val word = line.substringBefore(ARGUMENT_SEPARATOR)
    val argument = line.substringAfter(ARGUMENT_SEPARATOR, "").trim()
    val command = UserCommand.entries.firstOrNull { it.word == word } ?: return TypedLine.Unknown(word)
    return commandOf(command, argument)
}

private fun commandOf(command: UserCommand, argument: String): TypedLine =
    if (command.needsArgument && argument.isEmpty()) TypedLine.Misused(command) else TypedLine.Command(command, argument)
