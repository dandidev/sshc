package io.github.dandidev.sshc.terminal.internal

import io.github.dandidev.sshc.text.Text
import io.github.dandidev.sshc.text.TextStream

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
internal sealed interface ReadEvent {
    /** A finished line: non-empty, displayable text only. */
    data class Line(val text: String) : ReadEvent

    /** The terminal's cursor position report, counted from 1. */
    data class CursorPosition(val row: Int, val column: Int) : ReadEvent
}

/**
 * A reader that makes finished lines out of what a hostile client sends: at most [maxLineLength] characters,
 * displayable text only.
 */
internal class LineReader(private val maxLineLength: Int = MAX_LINE_LENGTH) {
    private val stream = TextStream()
    private val escapes = EscapeFilter()
    private val line = StringBuilder()

    /** Returns the lines and reports that [bytes] finish, in order. */
    fun read(bytes: ByteArray): List<ReadEvent> {
        val finished = mutableListOf<ReadEvent>()
        for (ch in stream.decode(bytes)) {
            if (!escapes.tryPassChar(ch)) {
                escapes.takeCursorPositionOrNull()?.let { finished += it }
                continue
            }
            when {
                ch == CARRIAGE_RETURN || ch == LINE_FEED -> finishLineOrNull()?.let { finished += ReadEvent.Line(it) }
                Text.isDisplayable(ch) && line.length < maxLineLength -> line.append(ch)
            }
        }
        return finished
    }

    private fun finishLineOrNull(): String? {
        // The length limit can cut a surrogate pair in half, which goes.
        val text = Text.of(line.toString()).displayable().toString().trim()
        line.clear()
        return text.ifEmpty { null }
    }
}
