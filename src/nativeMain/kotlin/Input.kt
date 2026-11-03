package io.github.dandidev.sshc

// What a finished input line asks for.
sealed interface Input {
    data object Quit : Input
    data object Help : Input
    data class Say(val text: String) : Input
    data class Nick(val name: String) : Input
    data class Color(val name: String) : Input
    data class Usage(val text: String) : Input
    data class Unknown(val command: String) : Input
}

// A line starting with "/" is always a command, so a typo can't leak to the chat.
// "//" sends a literal leading slash.
fun parseLine(line: String): Input {
    if (!line.startsWith("/")) return Input.Say(line)
    if (line.startsWith("//")) return Input.Say(line.substring(1))

    val command = line.substringBefore(' ')
    val argument = line.substringAfter(' ', "").trim()
    return when (command) {
        "/quit" -> Input.Quit
        "/help" -> Input.Help
        "/nick" -> if (argument.isEmpty()) Input.Usage("/nick <name>") else Input.Nick(argument)
        "/color" -> if (argument.isEmpty()) Input.Usage("/color <name>") else Input.Color(argument)
        else -> Input.Unknown(command)
    }
}

// Swallows terminal escape sequences (arrow keys, function keys, bracketed paste) from the input.
// Keeps its state between calls, because a sequence can span two reads.
class EscapeFilter {
    private enum class State { TEXT, ESCAPE, CSI, SS3 }

    private var state = State.TEXT

    // True if ch is ordinary input, false if it belongs to an escape sequence.
    fun accept(ch: Char): Boolean {
        // A control char can't be part of a sequence: Enter or Ctrl-C after a lone ESC still counts.
        if (ch != ESC && ch.code < 0x20) {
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
                '[' -> State.CSI
                'O' -> State.SS3
                else -> State.TEXT // Alt+key
            }
            State.CSI -> if (ch.code in 0x40..0x7E) state = State.TEXT // final byte
            State.SS3 -> state = State.TEXT
        }
        return false
    }

    private companion object {
        const val ESC = '\u001b'
    }
}
