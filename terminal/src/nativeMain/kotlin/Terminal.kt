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

/** The lines one read finished; [hasLineEnd] is true even for an empty line. */
public class TerminalInput(public val lines: List<String>, public val hasLineEnd: Boolean)

/**
 * One person's screen and keyboard for one connection, so that nobody else knows how a terminal in line mode
 * works. [output] only queues. Reactor thread only.
 */
public class Terminal(private val output: (String) -> Unit) {
    // The question goes out after the prompt, the answer arrives as if typed, and the next Enter reports it.
    private enum class WidthAnswer { NONE, TO_ASK, AWAITED, RECEIVED }

    private val reader = LineReader()
    private var isPromptShown = false
    private var width = DEFAULT_WIDTH
    private var widthAnswer = WidthAnswer.NONE
    private var isRlwrapOn = false

    /** Returns the lines [bytes] finish; a width answer among them counts only if it was asked for. */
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

    /** Carries out `/width` or `/rlwrap`; returns false if [line] is neither. */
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

    /** Writes [prompt] after each Enter, the only moment the typed line is known to be empty. */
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
     * Writes [lines] where [placement] says: the one way text other than the prompt reaches the screen. An empty
     * [lines] writes nothing, except that [Placement.Last] still ends the cursor's line.
     */
    public fun write(lines: List<StyledText>, placement: Placement) {
        when (placement) {
            Placement.Reply -> if (lines.isNotEmpty()) output(asLines(lines))
            is Placement.Event -> if (lines.isNotEmpty()) writeEvent(lines, placement.prompt)
            Placement.Last -> output(CRLF + asLines(lines))
        }
    }

    // Before the first prompt, as with the welcome, the lines are followed by it. After that they go above the
    // typed line, or with rlwrap on they replace it, followed by a new prompt.
    private fun writeEvent(lines: List<StyledText>, prompt: StyledText) {
        when {
            !isPromptShown -> {
                output(asLines(lines) + ansiOf(prompt))
                isPromptShown = true
            }
            isRlwrapOn -> output(CLEAR_LINE + asLines(lines) + ansiOf(prompt))
            else -> output(insertAboveTypedLine(lines.flatMap { wrapToWidth(ansiOf(it), width) }))
        }
    }

    private fun handleWidth(argument: String) {
        if (argument.isEmpty()) {
            widthAnswer = WidthAnswer.TO_ASK
            reply(PRESS_ENTER_FOR_SIZE)
            return
        }
        val columns = argument.toIntOrNull()
        if (columns == null || columns !in MIN_WIDTH..MAX_WIDTH) {
            reply(WIDTH_USAGE)
            return
        }
        width = columns
        widthAnswer = WidthAnswer.NONE
        reply(widthSetText())
    }

    private fun handleRlwrap(argument: String) {
        when (argument.lowercase()) {
            ON -> isRlwrapOn = true
            OFF -> isRlwrapOn = false
            else -> {
                reply(RLWRAP_USAGE)
                return
            }
        }
        reply(if (isRlwrapOn) RLWRAP_ON else RLWRAP_OFF)
    }

    // Only the first answer after asking counts: any other one may be a key, or a client's trick.
    private fun acceptWidthAnswer(column: Int) {
        if (widthAnswer != WidthAnswer.AWAITED) return
        width = column.coerceIn(MIN_WIDTH, MAX_WIDTH)
        widthAnswer = WidthAnswer.RECEIVED
    }

    private fun reportWidthAnswer() {
        when (widthAnswer) {
            WidthAnswer.RECEIVED -> reply(widthSetText())
            WidthAnswer.AWAITED -> reply(NO_SIZE_SENT)
            WidthAnswer.NONE, WidthAnswer.TO_ASK -> return
        }
        widthAnswer = WidthAnswer.NONE
    }

    private fun widthSetText() = "* width set to $width"

    private fun reply(text: String) = write(listOf(StyledText(Span(text))), Placement.Reply)
}

private fun asLines(lines: List<StyledText>): String = lines.joinToString("") { ansiOf(it) + CRLF }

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
