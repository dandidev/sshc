package io.github.dandidev.sshc.chat.internal

private const val COMMAND_PREFIX = "/"
private const val LITERAL_SLASH_PREFIX = "//"
private const val ARGUMENT_SEPARATOR = ' '
private const val COMMAND_QUIT = "/quit"
private const val COMMAND_HELP = "/help"
private const val COMMAND_NICK = "/nick"
private const val COMMAND_COLOR = "/color"
private const val COMMAND_WIDTH = "/width"
private const val COMMAND_RLWRAP = "/rlwrap"
private const val ON = "on"
private const val OFF = "off"

// A narrow width only costs the user who asks for it more rows; the upper limit only guards the parsing.
internal const val MIN_WIDTH = 1
internal const val MAX_WIDTH = 10_000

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
    data class Width(val columns: Int) : ParsedLine
    data object AskWidth : ParsedLine
    data class Rlwrap(val isOn: Boolean) : ParsedLine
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
        COMMAND_WIDTH -> parseWidth(argument)
        COMMAND_RLWRAP -> when (argument.lowercase()) {
            ON -> ParsedLine.Rlwrap(true)
            OFF -> ParsedLine.Rlwrap(false)
            else -> ParsedLine.Usage("$COMMAND_RLWRAP $ON|$OFF")
        }
        else -> ParsedLine.Unknown(command)
    }
}

// Without a number, the terminal is asked for its width.
private fun parseWidth(argument: String): ParsedLine {
    if (argument.isEmpty()) return ParsedLine.AskWidth
    val columns = argument.toIntOrNull()
    return if (columns != null && columns in MIN_WIDTH..MAX_WIDTH) ParsedLine.Width(columns) else ParsedLine.Usage("$COMMAND_WIDTH [columns]")
}

/**
 * Swallows terminal escape sequences (arrow keys, function keys, bracketed paste) from the input.
 *
 * Without it their tail would end up in messages as text like "[A". It keeps its state between
 * calls, because a sequence can span two reads. One sequence matters to the server: the terminal's
 * answer to `/width`, a cursor position report (`ESC [ row ; column R`). It is swallowed like the others,
 * and kept for [takeCursorPositionOrNull]. Ctrl-F3 sends the same shape in some terminals, so only the
 * caller can tell whether it was asked for.
 */
internal class EscapeFilter {
    private enum class State { TEXT, ESCAPE, CSI, SS3 }

    private var state = State.TEXT
    private val parameters = StringBuilder()
    private var isTooLong = false
    private var cursorPosition: InputEvent.CursorPosition? = null

    /** The cursor position report that ended the last swallowed sequence, once; null if there was none. */
    fun takeCursorPositionOrNull(): InputEvent.CursorPosition? = cursorPosition.also { cursorPosition = null }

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
                CSI_INTRODUCER -> State.CSI.also { parameters.clear(); isTooLong = false }
                SS3_INTRODUCER -> State.SS3
                else -> State.TEXT // Alt+key
            }
            State.CSI -> when {
                ch.code in CSI_FINAL_BYTES -> {
                    if (ch == CURSOR_POSITION_FINAL && !isTooLong) cursorPosition = cursorPositionOrNull(parameters)
                    state = State.TEXT
                }
                // A longer one is no report the server asked for; this bounds what a client can make it keep.
                parameters.length < MAX_PARAMETER_CHARS -> parameters.append(ch)
                else -> isTooLong = true
            }
            State.SS3 -> state = State.TEXT
        }
        return false
    }

    private fun cursorPositionOrNull(parameters: CharSequence): InputEvent.CursorPosition? {
        val numbers = CURSOR_POSITION_PARAMETERS.matchEntire(parameters)?.groupValues ?: return null
        val row = numbers[1].toIntOrNull() ?: return null
        val column = numbers[2].toIntOrNull() ?: return null
        return InputEvent.CursorPosition(row, column)
    }

    private companion object {
        const val ESC = '\u001b'
        const val CURSOR_POSITION_FINAL = 'R'
        const val MAX_PARAMETER_CHARS = 16
        val CURSOR_POSITION_PARAMETERS = Regex("(\\d+);(\\d+)")
        const val CSI_INTRODUCER = '['
        const val SS3_INTRODUCER = 'O'
        const val FIRST_PRINTABLE = 0x20
        val CSI_FINAL_BYTES = 0x40..0x7E
    }
}
