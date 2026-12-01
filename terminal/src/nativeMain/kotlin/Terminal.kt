package io.github.dandidev.sshc.terminal

import io.github.dandidev.sshc.terminal.internal.CLEAR_LINE
import io.github.dandidev.sshc.terminal.internal.CRLF
import io.github.dandidev.sshc.terminal.internal.CURSOR_POSITION_QUERY
import io.github.dandidev.sshc.terminal.internal.ReadEvent
import io.github.dandidev.sshc.terminal.internal.LineReader
import io.github.dandidev.sshc.terminal.internal.RESET
import io.github.dandidev.sshc.terminal.internal.containsLineEnd
import io.github.dandidev.sshc.terminal.internal.insertAboveTypedLine
import io.github.dandidev.sshc.terminal.internal.wrapToWidth

private const val DEFAULT_WIDTH = 80

// A narrow width only costs the user who asks for it more rows; the upper limit only guards the parsing.
private const val MIN_WIDTH = 1
private const val MAX_WIDTH = 10_000

private const val PRESS_ENTER_FOR_SIZE = "* press Enter to send your terminal size"
private const val RLWRAP_ON = "* rlwrap on"
private const val RLWRAP_OFF = "* rlwrap off"
private const val NO_SIZE_SENT = "* your terminal didn't send its size, try /width <columns>"

/** The lines one read finished; [hasLineEnd] is true even for an empty line. */
public class TypedLines(public val lines: List<String>, public val hasLineEnd: Boolean)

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
    public fun read(bytes: ByteArray): TypedLines {
        val lines = mutableListOf<String>()
        for (event in reader.read(bytes)) {
            when (event) {
                is ReadEvent.Line -> lines += event.text
                is ReadEvent.CursorPosition -> acceptWidthAnswer(event.column)
            }
        }
        return TypedLines(lines, containsLineEnd(bytes))
    }

    /** Asks the terminal for its width after the next prompt; the next Enter reports the answer, or that none came. */
    public fun askWidth() {
        widthAnswer = WidthAnswer.TO_ASK
        reply(PRESS_ENTER_FOR_SIZE)
    }

    /** Sets the width to [columns] and confirms it; returns false, writing nothing, if it's out of range. */
    public fun trySetWidth(columns: Int): Boolean {
        if (columns !in MIN_WIDTH..MAX_WIDTH) return false
        width = columns
        widthAnswer = WidthAnswer.NONE
        reply(widthSetText())
        return true
    }

    /** Switches to the rlwrap way of writing, as `rlwrap` holds the typed line, and confirms it. */
    public fun turnRlwrapOn() {
        isRlwrapOn = true
        reply(RLWRAP_ON)
    }

    /** Switches back to writing above the typed line, and confirms it. */
    public fun turnRlwrapOff() {
        isRlwrapOn = false
        reply(RLWRAP_OFF)
    }

    /** Shows [prompt] after each Enter, the only moment the typed line is known to be empty. */
    public fun showPrompt(prompt: StyledText) {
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
     * Shows [lines] where [placement] says: the one way text other than the prompt reaches the screen. An empty
     * [lines] shows nothing, except that [Placement.Last] still ends the cursor's line.
     */
    public fun show(lines: List<StyledText>, placement: Placement) {
        when (placement) {
            Placement.Reply -> if (lines.isNotEmpty()) output(wrappedLines(lines).joinToString("") { it + CRLF })
            is Placement.Meanwhile -> if (lines.isNotEmpty()) showMeanwhile(lines, placement.prompt)
            Placement.Last -> output(CRLF + asLines(lines))
        }
    }

    // Before the first prompt, as with the welcome, the lines are followed by it. After that they go above the
    // typed line, or with rlwrap on they replace it, followed by a new prompt.
    private fun showMeanwhile(lines: List<StyledText>, prompt: StyledText) {
        when {
            !isPromptShown -> {
                output(asLines(lines) + ansiOf(prompt))
                isPromptShown = true
            }
            isRlwrapOn -> output(CLEAR_LINE + asLines(lines) + ansiOf(prompt))
            else -> output(insertAboveTypedLine(wrappedLines(lines)))
        }
    }

    // Lines wider than the terminal break at a space where they can, as the terminal would cut a word.
    private fun wrappedLines(lines: List<StyledText>): List<String> = lines.flatMap { wrapToWidth(ansiOf(it), width) }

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

    private fun reply(text: String) = show(listOf(StyledText(Span(text))), Placement.Reply)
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
