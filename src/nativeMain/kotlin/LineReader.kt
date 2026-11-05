package io.github.dandidev.sshc

internal const val MAX_LINE_LENGTH = 1024

private const val CARRIAGE_RETURN = '\r'
private const val LINE_FEED = '\n'

/** Whether [bytes] contain a line end, even of an empty line, which [LineReader.readLines] doesn't report. */
internal fun containsLineEnd(bytes: ByteArray): Boolean =
    bytes.any { it == CARRIAGE_RETURN.code.toByte() || it == LINE_FEED.code.toByte() }

/**
 * Puts the bytes a client sends together into finished lines.
 *
 * The client's own terminal does the editing and normally sends whole lines, but nothing forces a
 * client to behave: it can split a character across reads, send terminal codes or never end a line.
 * So this keeps at most [maxLineLength] characters of a line, and passes on only displayable text.
 */
internal class LineReader(private val maxLineLength: Int = MAX_LINE_LENGTH) {
    private val utf8 = Utf8Decoder()
    private val escapes = EscapeFilter()
    private val line = StringBuilder()

    /** Takes newly read [bytes], and returns the non-empty lines they finish. */
    fun readLines(bytes: ByteArray): List<String> {
        val finished = mutableListOf<String>()
        for (ch in utf8.decode(bytes)) {
            if (!escapes.isTextAfter(ch)) continue
            when {
                ch == CARRIAGE_RETURN || ch == LINE_FEED -> finishLineOrNull()?.let { finished += it }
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
