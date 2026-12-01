package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Renaming
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.log.quoted
import io.github.dandidev.sshc.terminal.Terminal
import io.github.dandidev.sshc.view.Notice

private const val COMMAND_PREFIX = "/"
private const val LITERAL_SLASH_PREFIX = "//"

private const val ARGUMENT_SEPARATOR = ' '
private const val RLWRAP_ON = "on"
private const val RLWRAP_OFF = "off"
private const val RANDOM_COLOR = "random"

/**
 * Everything a command may act on during one visit; what changes the chat is proposed, which returns what became of
 * it, with [pickColor] for chance.
 */
internal class CommandContext(
    val fingerprint: Fingerprint,
    val clientAddress: String,
    val terminal: Terminal,
    val propose: (ChatCommand) -> CommandOutcome,
    val pickColor: () -> NickColor,
    val show: (Notice) -> Unit,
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
    /** Whether the visit ends once the command is carried out. */
    val endsVisit: Boolean = false,
) {
    NICK("/nick", "<name>", "change your name", needsArgument = true) {
        override fun run(argument: String, context: CommandContext) {
            val outcome = context.propose(ChatCommand.ChangeNick(context.fingerprint, argument))
            logRenaming(context, argument, outcome)
            noticeOfRenamingOrNull(argument, outcome)?.let(context.show)
        }
    },
    COLOR("/color", "<name>", "change your color (/color random picks one)", needsArgument = true) {
        override fun run(argument: String, context: CommandContext) {
            val color = if (argument.equals(RANDOM_COLOR, ignoreCase = true)) context.pickColor() else NickColor.namedOrNull(argument)
            if (color == null) return context.show(Notice.UnknownColor(NickColor.entries.map { it.label }))
            val outcome = context.propose(ChatCommand.ChangeColor(context.fingerprint, color))
            if (outcome is CommandOutcome.ColorChanged) context.show(Notice.ColorChanged(outcome.color))
        }
    },
    QUIT("/quit", "", "leave (or Ctrl-C, Ctrl-D)", needsArgument = false, endsVisit = true),
    HELP("/help", "", help = null, needsArgument = false) {
        override fun run(argument: String, context: CommandContext) = context.show(Notice.Help(HELP_LINES))
    },
    WIDTH("/width", "[columns]", "wrap messages at that width; alone, ask your terminal", needsArgument = false) {
        override fun run(argument: String, context: CommandContext) {
            if (argument.isEmpty()) {
                context.terminal.askWidth()
                return context.show(Notice.PressEnterForSize)
            }
            val columns = argument.toIntOrNull()
            val isSet = columns != null && context.terminal.trySetWidth(columns)
            context.show(if (isSet) Notice.WidthSet(columns) else usage())
        }
    },
    RLWRAP("/rlwrap", "$RLWRAP_ON|$RLWRAP_OFF", "on if you joined with rlwrap -A ssh -T -p <port> <name>@<host>", needsArgument = true) {
        override fun run(argument: String, context: CommandContext) = when (argument.lowercase()) {
            RLWRAP_ON -> {
                context.terminal.turnRlwrapOn()
                context.show(Notice.RlwrapOn)
            }
            RLWRAP_OFF -> {
                context.terminal.turnRlwrapOff()
                context.show(Notice.RlwrapOff)
            }
            else -> context.show(usage())
        }
    },
    ;

    /**
     * Carries out what the command does, with the [argument] after its word, already trimmed; one that only ends the
     * visit does nothing here.
     */
    open fun run(argument: String, context: CommandContext) {}

    /** Returns the notice that tells how to use the command. */
    fun usage(): Notice = Notice.Usage("$word $arguments".trim())
}

// What /help shows besides the commands: keys and forms that aren't commands.
private val HELP_EXTRAS = listOf(
    "Ctrl-R" to "show again what you are typing",
    "//text" to "send text starting with a slash",
)

/** The lines `/help` shows: every listed command from [UserCommand], then [HELP_EXTRAS], in aligned columns. */
internal val HELP_LINES: List<String> = run {
    val commands = UserCommand.entries.mapNotNull { command -> command.help?.let { "${command.word} ${command.arguments}".trim() to it } }
    val entries = commands + HELP_EXTRAS
    val column = entries.maxOf { it.first.length } + 1
    entries.map { (syntax, help) -> "* ${syntax.padEnd(column)}$help" }
}

// Every answer a wish for another nick gets is logged, with the nick the person had when the chat decided, unless the
// person isn't in the chat: then there is no nick to change.
private fun logRenaming(context: CommandContext, wantedNick: String, outcome: CommandOutcome) {
    fun line(oldNick: String, what: String) = Log.info(
        UserCommandLogEvent.NICK,
        what,
        address = context.clientAddress,
        fingerprint = context.fingerprint.text,
        nick = oldNick,
    )
    fun refused(oldNick: String, why: String) = line(oldNick, "not changed to ${quoted(wantedNick)}: $why")
    when (outcome) {
        is Renaming.Renamed -> line(outcome.oldNick, "changed to ${quoted(outcome.newNick)}")
        is Renaming.NickTaken -> refused(outcome.oldNick, "nick taken")
        is Renaming.NickNotAllowed -> refused(outcome.oldNick, "nick not allowed")
        is Renaming.Unchanged -> refused(outcome.oldNick, "unchanged")
        CommandOutcome.NotInChat -> {}
        is Admission, CommandOutcome.Applied, is CommandOutcome.ColorChanged ->
            error("a wish for another nick is answered with a renaming")
    }
}

// What the person who wished for [wantedNick] is told, or null if nothing: a new nick the whole room hears of, and
// someone not in the chat has nobody to tell.
private fun noticeOfRenamingOrNull(wantedNick: String, outcome: CommandOutcome): Notice? = when (outcome) {
    is Renaming.Renamed, CommandOutcome.NotInChat -> null
    is Renaming.NickTaken -> Notice.NickChangeTaken(wantedNick)
    is Renaming.NickNotAllowed -> Notice.NickChangeNotAllowed
    is Renaming.Unchanged -> Notice.NickUnchanged(outcome.oldNick)
    is Admission, CommandOutcome.Applied, is CommandOutcome.ColorChanged ->
        error("a wish for another nick is answered with a renaming")
}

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
