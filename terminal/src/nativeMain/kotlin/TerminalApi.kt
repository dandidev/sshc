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

// The API of the module `terminal`: the only file that declares anything public. Lines go in as [StyledText] to a
// [Terminal], which alone turns colors into terminal codes; only the module `screen` uses it.

private const val DEFAULT_WIDTH = 80

// A narrow width only costs the user who asks for it more rows; the upper limit only guards the parsing.
private const val MIN_WIDTH = 1
private const val MAX_WIDTH = 10_000

/**
 * One person's screen and keyboard for one connection, so that nobody else knows how a terminal in line mode
 * works, while it knows none of the words the person reads. [output] only queues; [prompt] is asked each time a
 * prompt is written; [widthReport] gives the lines that tell what became of [askWidth]: the width the terminal
 * sent, or null if it sent none. Someone who is shown only replies or last lines needs neither. Reactor thread only.
 */
public class Terminal(
    private val output: (String) -> Unit,
    private val prompt: () -> StyledText = { StyledText() },
    private val widthReport: (columns: Int?) -> List<StyledText> = { emptyList() },
) {
    // The question goes out after the prompt, the answer arrives as if typed, and the next Enter reports it.
    private enum class WidthAnswer { NONE, TO_ASK, AWAITED, RECEIVED }

    private val reader = LineReader()
    private var isPromptShown = false
    private var width = DEFAULT_WIDTH
    private var widthAnswer = WidthAnswer.NONE
    private var isRlwrapOn = false

    /**
     * Passes each line that [bytes] finish to [onLine], then writes the prompt if an Enter was among them, as only
     * then is the typed line known to be empty. Once [onLine] returns false, the other lines are dropped and no
     * prompt follows. A width answer among the bytes counts only if it was asked for.
     */
    public fun read(bytes: ByteArray, onLine: (String) -> Boolean) {
        val events = reader.read(bytes)
        // Before the lines, so that what one of them sets is not overwritten by an answer.
        for (answer in events.filterIsInstance<ReadEvent.CursorPosition>()) acceptWidthAnswer(answer.column)
        for (line in events.filterIsInstance<ReadEvent.Line>()) {
            if (!onLine(line.text)) return
        }
        if (containsLineEnd(bytes)) showPrompt()
    }

    /** Asks the terminal for its width after the next prompt; the next Enter reports the answer, or that none came. */
    public fun askWidth() {
        widthAnswer = WidthAnswer.TO_ASK
    }

    /** Sets the width to [columns]; returns false if it's out of range. */
    public fun trySetWidth(columns: Int): Boolean {
        if (columns !in MIN_WIDTH..MAX_WIDTH) return false
        width = columns
        widthAnswer = WidthAnswer.NONE
        return true
    }

    /** Switches to the rlwrap way of writing, as `rlwrap` holds the typed line. */
    public fun turnRlwrapOn() {
        isRlwrapOn = true
    }

    /** Switches back to writing above the typed line. */
    public fun turnRlwrapOff() {
        isRlwrapOn = false
    }

    /** Shows [lines] where the cursor is, as the reply to what the person has just entered; none show nothing. */
    public fun show(lines: List<StyledText>) {
        if (lines.isNotEmpty()) output(wrappedLines(lines).joinToString("") { it + CRLF })
    }

    /**
     * Shows [lines] about what happened while the person may be typing: above the typed line, or followed by the
     * prompt where there is no typed line to keep; none show nothing.
     */
    public fun showMeanwhile(lines: List<StyledText>) {
        // Before the first prompt, as with the welcome, the lines are followed by it. After that they go above the
        // typed line, or with rlwrap on they replace it, followed by a new prompt.
        when {
            lines.isEmpty() -> return
            !isPromptShown -> {
                output(asLines(lines) + ansiOf(prompt()))
                isPromptShown = true
            }
            isRlwrapOn -> output(CLEAR_LINE + asLines(lines) + ansiOf(prompt()))
            else -> output(insertAboveTypedLine(wrappedLines(lines)))
        }
    }

    /** Ends the cursor's line and shows [lines] as the last of the connection, each on a line of its own. */
    public fun showLast(lines: List<StyledText> = emptyList()) {
        output(CRLF + asLines(lines))
    }

    private fun showPrompt() {
        reportWidthAnswer()
        output(CLEAR_LINE + ansiOf(prompt()))
        isPromptShown = true
        // After the prompt: the answer shows where the user types, and is part of their next line.
        if (widthAnswer == WidthAnswer.TO_ASK) {
            output(CURSOR_POSITION_QUERY)
            widthAnswer = WidthAnswer.AWAITED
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
            WidthAnswer.RECEIVED -> show(widthReport(width))
            WidthAnswer.AWAITED -> show(widthReport(null))
            WidthAnswer.NONE, WidthAnswer.TO_ASK -> return
        }
        widthAnswer = WidthAnswer.NONE
    }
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

/** The colors a terminal shows text in. */
public enum class TextColor {
    RED, GREEN, YELLOW, BLUE, MAGENTA, CYAN, ORANGE, PINK,
}

/** A piece of text in [color], or in the terminal's own color when that's null. */
public data class TextSpan(val text: String, val color: TextColor? = null)

/** A line of text with colors but no terminal codes, as only the [Terminal] turns colors into codes. */
public class StyledText(public val spans: List<TextSpan>) {
    public constructor(vararg spans: TextSpan) : this(spans.toList())

    /** The text without its colors. */
    public val plain: String get() = spans.joinToString("") { it.text }

    override fun equals(other: Any?): Boolean = other is StyledText && other.spans == spans

    override fun hashCode(): Int = spans.hashCode()

    override fun toString(): String = spans.toString()
}
