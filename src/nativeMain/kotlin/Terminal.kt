package io.github.dandidev.sshc

internal const val CRLF = "\r\n"
internal const val MAX_LINE_LENGTH = 1024

private const val CTRL_C = '\u0003'
private const val CTRL_D = '\u0004'
private const val CARRIAGE_RETURN = '\r'
private const val LINE_FEED = '\n'
private const val DELETE = '\u007f'
private const val BACKSPACE = '\b'
private const val PROMPT_SUFFIX = ": "
private const val CLEAR_FROM_LINE_START = "\r\u001b[J"

/**
 * What the user finished typing.
 *
 * It lets the terminal report finished input one piece at a time, so the caller can act on it, and
 * redraw, before the terminal goes on.
 */
internal sealed interface TerminalInput {
    data class Line(val text: String) : TerminalInput
    data object Quit : TerminalInput
}

/**
 * One user's terminal: line editing, echo, and keeping the input line intact below incoming text.
 *
 * A raw-mode client leaves all of that to the server. It knows nothing about SSH: bytes come in
 * through [accept], and screen output goes out through [write], so it can be tested with a string.
 */
internal class Terminal(
    private val write: (String) -> Unit,
    private val prompt: () -> Profile,
    var columns: Int = DEFAULT_TERMINAL_COLUMNS,
) {
    private val utf8 = Utf8Decoder()
    private val escapes = EscapeFilter()
    private val line = StringBuilder()
    private var inputWidth = 0 // columns the prompt and input occupy on the screen right now
    private var pending = ""
    private var position = 0

    /** Takes newly read [bytes]; [next] then goes through them. */
    fun accept(bytes: ByteArray) {
        pending = utf8.decode(bytes)
        position = 0
    }

    /**
     * Applies accepted input up to the next finished line, null if it runs out first.
     * Screen output is collected and sent in one go: a redraw costs a whole line, so it must not
     * be something each byte of input can trigger.
     */
    fun next(): TerminalInput? {
        val echo = StringBuilder()
        var redraw = false

        fun flushScreen() {
            if (redraw) write(clearInput() + drawInput())
            else if (echo.isNotEmpty()) {
                write(echo.toString())
                inputWidth += displayWidth(echo)
            }
            redraw = false
            echo.clear()
        }

        while (position < pending.length) {
            val ch = pending[position]
            val char = pending.substring(position, position + pending.charSizeAt(position))
            position += char.length
            if (!escapes.accept(ch)) continue
            when {
                ch == CARRIAGE_RETURN || ch == LINE_FEED -> {
                    flushScreen()
                    write(CRLF)
                    val text = line.toString().trim()
                    line.clear()
                    if (text.isEmpty()) showPrompt() else return TerminalInput.Line(text)
                }
                // The client's raw-mode pty sends these as plain bytes.
                ch == CTRL_C || ch == CTRL_D -> {
                    flushScreen()
                    write(CRLF) // leave the user's shell prompt on a fresh line
                    return TerminalInput.Quit
                }
                // The terminal knows best how wide the character was and where the line wrapped,
                // so redraw instead of trying to erase it in place.
                ch == DELETE || ch == BACKSPACE -> {
                    if (line.isNotEmpty()) {
                        line.deleteLastChar()
                        redraw = true
                    }
                }
                // A full line drops further input, so a client can't grow the buffer without bound.
                isDisplayable(ch) -> {
                    if (line.length + char.length <= MAX_LINE_LENGTH) {
                        line.append(char)
                        echo.append(char)
                    }
                }
                // Everything else (tab, other ctrl keys) is discarded.
            }
        }
        flushScreen()
        return null
    }

    /** Draws the prompt and the current input at the cursor. */
    fun showPrompt() = write(drawInput())

    /** For text at the start of a fresh line, before showPrompt. */
    fun print(text: String) = write(text)

    /** Shows lines above the input, which stays intact below them. */
    fun showAbove(lines: List<String>) {
        val text = lines.joinToString("") { it + CRLF }
        write(clearInput() + text + drawInput())
    }

    // Escape codes that erase the input, however many rows it has wrapped onto.
    private fun clearInput(): String {
        val rows = rowsAboveCursor(width = inputWidth, columns = columns)
        return (if (rows > 0) "\u001b[${rows}A" else "") + CLEAR_FROM_LINE_START
    }

    // Prompt + current input, remembering how wide it is so clearInput can erase it later.
    private fun drawInput(): String {
        val user = prompt()
        inputWidth = displayWidth(user.nick) + PROMPT_SUFFIX.length + displayWidth(line)
        return colored(user) + PROMPT_SUFFIX + line
    }
}
