package io.github.dandidev.sshc

internal const val DEFAULT_TERMINAL_COLUMNS = 80

private const val BYTE_MASK = 0xFF
private const val CONTINUATION_MASK = 0xC0
private const val CONTINUATION_BITS = 0x80
private const val MAX_BYTES_BEFORE_LAST = 3
private val TWO_BYTE_LEADS = 0xC2..0xDF
private val THREE_BYTE_LEADS = 0xE0..0xEF
private val FOUR_BYTE_LEADS = 0xF0..0xF4

private const val SUPPLEMENTARY_PLANES_START = 0x10000
private const val HIGH_SURROGATE_SHIFT = 10

private val ZERO_WIDTH_RANGES = listOf(
    0x0300..0x036F, 0x1AB0..0x1AFF, 0x1DC0..0x1DFF, 0x200B..0x200F, 0x20D0..0x20FF,
    0xFE00..0xFE0F, 0xFE20..0xFE2F, 0xFEFF..0xFEFF, 0xE0100..0xE01EF,
)
private val DOUBLE_WIDTH_RANGES = listOf(
    0x1100..0x115F, 0x2E80..0x303E, 0x3040..0xA4CF, 0xAC00..0xD7A3, 0xF900..0xFAFF,
    0xFE30..0xFE6F, 0xFF00..0xFF60, 0xFFE0..0xFFE6, 0x1F300..0x1F64F, 0x1F680..0x1F6FF,
    0x1F900..0x1F9FF, 0x20000..0x3FFFD,
)

/**
 * Decodes a byte stream whose reads can end in the middle of a multi-byte character.
 *
 * Decoding each read alone would turn such a character into replacement characters, so this holds
 * back an unfinished one until its remaining bytes arrive.
 */
internal class Utf8Decoder {
    private var pending = ByteArray(0)

    /** Returns the complete characters so far, holding back any unfinished one at the end of [chunk]. */
    fun decode(chunk: ByteArray): String {
        val bytes = pending + chunk
        val complete = bytes.size - unfinishedTailLength(bytes)
        pending = bytes.copyOfRange(complete, bytes.size)
        return bytes.decodeToString(0, complete)
    }

    private fun unfinishedTailLength(bytes: ByteArray): Int {
        for (back in 1..minOf(MAX_BYTES_BEFORE_LAST, bytes.size)) {
            val byte = bytes[bytes.size - back].toInt() and BYTE_MASK
            if (byte and CONTINUATION_MASK == CONTINUATION_BITS) continue // continuation byte: keep looking for the lead byte
            val needed = when (byte) {
                in TWO_BYTE_LEADS -> 2
                in THREE_BYTE_LEADS -> 3
                in FOUR_BYTE_LEADS -> 4
                else -> 1
            }
            return if (needed > back) back else 0
        }
        return 0
    }
}

/** Number of UTF-16 units of the character starting at index. */
internal fun String.charSizeAt(index: Int): Int =
    if (this[index].isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) 2 else 1

/** Removes the last character, both halves of it if it's a surrogate pair. */
internal fun StringBuilder.deleteLastChar() {
    if (isEmpty()) return
    val pair = length >= 2 && this[length - 1].isLowSurrogate() && this[length - 2].isHighSurrogate()
    setLength(length - if (pair) 2 else 1)
}

/**
 * Terminal columns taken up by text. An approximation of wcwidth: it covers combining marks,
 * CJK and emoji, but terminals disagree on the rarer cases, such as joined emoji sequences.
 */
internal fun displayWidth(text: CharSequence): Int {
    var width = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        val codePoint = if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
            i++
            SUPPLEMENTARY_PLANES_START + ((ch.code - Char.MIN_HIGH_SURROGATE.code) shl HIGH_SURROGATE_SHIFT) +
                (text[i].code - Char.MIN_LOW_SURROGATE.code)
        } else ch.code
        width += codePointWidth(codePoint)
        i++
    }
    return width
}

private fun codePointWidth(codePoint: Int): Int = when {
    ZERO_WIDTH_RANGES.any { codePoint in it } -> 0
    DOUBLE_WIDTH_RANGES.any { codePoint in it } -> 2
    else -> 1
}

/**
 * Rows between the first row of the input and the cursor at its end. A line that exactly fills
 * a row hasn't wrapped yet: terminals wait for the next character before moving down.
 */
internal fun rowsAboveCursor(width: Int, columns: Int): Int = if (width <= 0) 0 else (width - 1) / columns

/** A pty may report 0 columns, meaning "unknown". */
internal fun usableColumns(reported: Int): Int = if (reported > 0) reported else DEFAULT_TERMINAL_COLUMNS
