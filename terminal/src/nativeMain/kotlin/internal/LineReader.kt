package io.github.dandidev.sshc.terminal.internal

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable

internal const val MAX_LINE_LENGTH = 1024

private const val CARRIAGE_RETURN = '\r'
private const val LINE_FEED = '\n'

/** Whether [bytes] contain a line end, even of an empty line, which [LineReader.readLines] doesn't report. */
internal fun containsLineEnd(bytes: ByteArray): Boolean =
    bytes.any { it == CARRIAGE_RETURN.code.toByte() || it == LINE_FEED.code.toByte() }

/**
 * Something a client sent that the server acts on: a finished line, or a terminal's answer.
 *
 * Not everything that arrives is text: a terminal answers a query as if the user typed it. A closed set
 * of variants keeps each kind handled on purpose, where a new kind would otherwise slip through as text.
 */
internal sealed interface InputEvent {
    /** A non-empty line the user finished with Enter, displayable text only. */
    data class Line(val text: String) : InputEvent

    /** The terminal's cursor position report: where its cursor is, counted from 1. */
    data class CursorPosition(val row: Int, val column: Int) : InputEvent
}

/**
 * Puts the bytes a client sends together into finished lines.
 *
 * The client's own terminal does the editing and normally sends whole lines, but nothing forces a
 * client to behave: it can split a character across reads, send terminal codes or never end a line.
 * So this keeps at most [maxLineLength] characters of a line, and passes on only displayable text, and
 * the terminal's cursor position reports as events of their own.
 */
internal class LineReader(private val maxLineLength: Int = MAX_LINE_LENGTH) {
    private val utf8 = Utf8Decoder()
    private val escapes = EscapeFilter()
    private val line = StringBuilder()

    /** Takes newly read [bytes], and returns the non-empty lines and reports they finish, in their order. */
    fun read(bytes: ByteArray): List<InputEvent> {
        val finished = mutableListOf<InputEvent>()
        for (ch in utf8.decode(bytes)) {
            if (!escapes.tryPassChar(ch)) {
                escapes.takeCursorPositionOrNull()?.let { finished += it }
                continue
            }
            when {
                ch == CARRIAGE_RETURN || ch == LINE_FEED -> finishLineOrNull()?.let { finished += InputEvent.Line(it) }
                isDisplayable(ch) && line.length < maxLineLength -> line.append(ch)
            }
        }
        return finished
    }

    private fun finishLineOrNull(): String? {
        // The length limit can cut a surrogate pair in half.
        if (line.lastOrNull()?.isHighSurrogate() == true) line.setLength(line.length - 1)
        val text = line.toString().trim()
        line.clear()
        return text.ifEmpty { null }
    }
}
