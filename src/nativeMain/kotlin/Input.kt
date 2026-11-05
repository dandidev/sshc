package io.github.dandidev.sshc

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
 * "//" sends a literal leading slash.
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

/**
 * Swallows terminal escape sequences (arrow keys, function keys, bracketed paste) from the input.
 *
 * Without it their tail would end up in messages as text like "[A". It keeps its state between
 * calls, because a sequence can span two reads.
 */
internal class EscapeFilter {
    private enum class State { TEXT, ESCAPE, CSI, SS3 }

    private var state = State.TEXT

    /** True if ch is ordinary input, false if it belongs to an escape sequence. */
    fun tryPassChar(ch: Char): Boolean {
        // A control char can't be part of a sequence: Enter or Ctrl-C after a lone ESC still counts.
        if (ch != ESC && ch.code < FIRST_PRINTABLE) {
            state = State.TEXT
            return true
        }
        when (state) {
            State.TEXT -> {
                if (ch != ESC) return true
                state = State.ESCAPE
            }
            State.ESCAPE -> state = when (ch) {
                ESC -> State.ESCAPE
                CSI_INTRODUCER -> State.CSI
                SS3_INTRODUCER -> State.SS3
                else -> State.TEXT // Alt+key
            }
            State.CSI -> if (ch.code in CSI_FINAL_BYTES) state = State.TEXT
            State.SS3 -> state = State.TEXT
        }
        return false
    }

    private companion object {
        const val ESC = '\u001b'
        const val CSI_INTRODUCER = '['
        const val SS3_INTRODUCER = 'O'
        const val FIRST_PRINTABLE = 0x20
        val CSI_FINAL_BYTES = 0x40..0x7E
    }
}
