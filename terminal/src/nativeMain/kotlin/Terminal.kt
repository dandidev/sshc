package io.github.dandidev.sshc.terminal

import io.github.dandidev.sshc.terminal.internal.CLEAR_LINE
import io.github.dandidev.sshc.terminal.internal.CRLF
import io.github.dandidev.sshc.terminal.internal.CURSOR_POSITION_QUERY
import io.github.dandidev.sshc.terminal.internal.InputEvent
import io.github.dandidev.sshc.terminal.internal.LineReader
import io.github.dandidev.sshc.terminal.internal.RESET
import io.github.dandidev.sshc.terminal.internal.containsLineEnd
import io.github.dandidev.sshc.terminal.internal.insertAboveTypedLine
import io.github.dandidev.sshc.terminal.internal.wrapToWidth

private const val ARGUMENT_SEPARATOR = ' '
private const val COMMAND_WIDTH = "/width"
private const val COMMAND_RLWRAP = "/rlwrap"
private const val ON = "on"
private const val OFF = "off"
private const val DEFAULT_WIDTH = 80

// A narrow width only costs the user who asks for it more rows; the upper limit only guards the parsing.
private const val MIN_WIDTH = 1
private const val MAX_WIDTH = 10_000

private const val PRESS_ENTER_FOR_SIZE = "* press Enter to send your terminal size"
private const val RLWRAP_ON = "* rlwrap on"
private const val RLWRAP_OFF = "* rlwrap off"
private const val NO_SIZE_SENT = "* your terminal didn't send its size, try /width <columns>"
private const val WIDTH_USAGE = "* usage: $COMMAND_WIDTH [columns]"
private const val RLWRAP_USAGE = "* usage: $COMMAND_RLWRAP $ON|$OFF"

/** What one read gave: the finished [lines], in order, and whether it held a line end, even of an empty line. */
public class TerminalInput(public val lines: List<String>, public val hasLineEnd: Boolean)

/**
 * One person's screen and keyboard, for as long as one connection lasts.
 *
 * It exists so that nobody else knows how a terminal in line mode works: it makes finished lines out of
 * whatever bytes arrive, writes a prompt after each Enter, the only moment the line is known to be empty, and
 * puts later text above the line being typed, wrapped to the width, or, with rlwrap on, clears the line and
 * writes a new prompt, as `rlwrap` holds the typed line. `/width` and `/rlwrap` are its own commands. Its text
 * goes to [output], which only queues it. Reactor thread only.
 */
public class Terminal(private val output: (String) -> Unit) {
    // Where asking the terminal for its width stands: the question goes out after the prompt, the answer
    // arrives as if typed, and the next Enter reports what happened.
    private enum class WidthAnswer { NONE, TO_ASK, AWAITED, RECEIVED }

    private val reader = LineReader()
    private var isPromptShown = false
    private var width = DEFAULT_WIDTH
    private var widthAnswer = WidthAnswer.NONE
    private var isRlwrapOn = false

    /**
     * Takes newly read [bytes] and returns the lines they finish. The terminal's answer to a width question
     * counts only when it was asked for; the next prompt confirms it.
     */
    public fun read(bytes: ByteArray): TerminalInput {
        val lines = mutableListOf<String>()
        for (event in reader.read(bytes)) {
            when (event) {
                is InputEvent.Line -> lines += event.text
                is InputEvent.CursorPosition -> acceptWidthAnswer(event.column)
            }
        }
        return TerminalInput(lines, containsLineEnd(bytes))
    }

    /** Carries out [line] if it's one of the terminal's own commands, `/width` or `/rlwrap`, and says whether it was. */
    public fun tryHandleCommand(line: String): Boolean {
        val command = line.substringBefore(ARGUMENT_SEPARATOR)
        val argument = line.substringAfter(ARGUMENT_SEPARATOR, "").trim()
        when (command) {
            COMMAND_WIDTH -> handleWidth(argument)
            COMMAND_RLWRAP -> handleRlwrap(argument)
            else -> return false
        }
        return true
    }

    /** Writes [prompt] on the line the user is about to type on, after each Enter. */
    public fun prompt(prompt: StyledText) {
        reportWidthAnswer()
        output(CLEAR_LINE + ansiOf(prompt))
        isPromptShown = true
        // After the prompt: the answer shows where the user types, and is part of their next line.
        if (widthAnswer == WidthAnswer.TO_ASK) {
            output(CURSOR_POSITION_QUERY)
            widthAnswer = WidthAnswer.AWAITED
        }
    }

    /**
     * Shows [lines] that happened while the user may be typing. Until the first prompt, as with the welcome,
     * they are followed by [prompt]. After that, by default they go above the typed line, which moves down
     * unchanged: clearing it would leave text on the client that it can't see but still erases and sends.
     * With rlwrap on, the line is cleared, and the lines and a new [prompt] take its place.
     */
    public fun show(lines: List<StyledText>, prompt: StyledText) {
        if (lines.isEmpty()) return
        when {
            !isPromptShown -> {
                output(lines.joinToString("", postfix = ansiOf(prompt)) { ansiOf(it) + CRLF })
                isPromptShown = true
            }
            isRlwrapOn -> output(lines.joinToString("", CLEAR_LINE, ansiOf(prompt)) { ansiOf(it) + CRLF })
            else -> output(insertAboveTypedLine(lines.flatMap { wrapToWidth(ansiOf(it), width) }))
        }
    }

    /** Writes [text] as a line of its own, where the cursor is: a reply right after the user's Enter. */
    public fun writeLine(text: String) {
        output(text + CRLF)
    }

    /** Writes each of [lines] as a line of its own, in one piece, where the cursor is. */
    public fun writeLines(lines: List<String>) {
        output(lines.joinToString("") { it + CRLF })
    }

    /** Ends the line the cursor is on, so that what comes next starts on a line of its own. */
    public fun newLine() {
        output(CRLF)
    }

    private fun handleWidth(argument: String) {
        if (argument.isEmpty()) {
            widthAnswer = WidthAnswer.TO_ASK
            writeLine(PRESS_ENTER_FOR_SIZE)
            return
        }
        val columns = argument.toIntOrNull()
        if (columns == null || columns !in MIN_WIDTH..MAX_WIDTH) {
            writeLine(WIDTH_USAGE)
            return
        }
        width = columns
        widthAnswer = WidthAnswer.NONE
        writeLine(widthSetText())
    }

    private fun handleRlwrap(argument: String) {
        when (argument.lowercase()) {
            ON -> isRlwrapOn = true
            OFF -> isRlwrapOn = false
            else -> {
                writeLine(RLWRAP_USAGE)
                return
            }
        }
        writeLine(if (isRlwrapOn) RLWRAP_ON else RLWRAP_OFF)
    }

    // Only the first answer after asking counts: any other one may be a key, or a client's trick.
    private fun acceptWidthAnswer(column: Int) {
        if (widthAnswer != WidthAnswer.AWAITED) return
        width = column.coerceIn(MIN_WIDTH, MAX_WIDTH)
        widthAnswer = WidthAnswer.RECEIVED
    }

    private fun reportWidthAnswer() {
        when (widthAnswer) {
            WidthAnswer.RECEIVED -> writeLine(widthSetText())
            WidthAnswer.AWAITED -> writeLine(NO_SIZE_SENT)
            WidthAnswer.NONE, WidthAnswer.TO_ASK -> return
        }
        widthAnswer = WidthAnswer.NONE
    }

    private fun widthSetText() = "* width set to $width"
}

private fun ansiOf(text: StyledText): String = text.spans.joinToString("") { span ->
    val color = span.color ?: return@joinToString span.text
    "${ansiOf(color)}${span.text}$RESET"
}

private fun ansiOf(color: TextColor): String = when (color) {
    TextColor.RED -> "\u001b[31m"
    TextColor.GREEN -> "\u001b[32m"
    TextColor.YELLOW -> "\u001b[33m"
    TextColor.BLUE -> "\u001b[34m"
    TextColor.MAGENTA -> "\u001b[35m"
    TextColor.CYAN -> "\u001b[36m"
    TextColor.ORANGE -> "\u001b[38;5;208m" // 256-color palette
    TextColor.PINK -> "\u001b[38;5;213m"
}
