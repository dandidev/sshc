package io.github.dandidev.sshc.terminal.internal

import io.github.dandidev.sshc.terminal.DisplayText.isDisplayable

internal const val MAX_LINE_LENGTH = 1024

private const val CARRIAGE_RETURN = '\r'
private const val LINE_FEED = '\n'

/** Whether [bytes] hold a line end, even of an empty line, which [LineReader.read] doesn't report. */
internal fun containsLineEnd(bytes: ByteArray): Boolean =
    bytes.any { it == CARRIAGE_RETURN.code.toByte() || it == LINE_FEED.code.toByte() }

/**
 * Something a client sent that the server acts on: a finished line, or a terminal's answer, which arrives as if
 * typed.
 */
internal sealed interface InputEvent {
    /** A finished line: non-empty, displayable text only. */
    data class Line(val text: String) : InputEvent

    /** The terminal's cursor position report, counted from 1. */
    data class CursorPosition(val row: Int, val column: Int) : InputEvent
}

/**
 * A reader that makes finished lines out of what a hostile client sends: at most [maxLineLength] characters,
 * displayable text only.
 */
internal class LineReader(private val maxLineLength: Int = MAX_LINE_LENGTH) {
    private val utf8 = Utf8Decoder()
    private val escapes = EscapeFilter()
    private val line = StringBuilder()

    /** Returns the lines and reports that [bytes] finish, in order. */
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
