package io.github.dandidev.sshc

const val DEFAULT_TERMINAL_COLUMNS = 80

// Decodes a byte stream whose reads can end in the middle of a multi-byte character.
// Holds back an unfinished character until its remaining bytes arrive.
class Utf8Decoder {
    private var pending = ByteArray(0)

    fun decode(chunk: ByteArray): String {
        val bytes = pending + chunk
        val complete = bytes.size - unfinishedTailLength(bytes)
        pending = bytes.copyOfRange(complete, bytes.size)
        return bytes.decodeToString(0, complete)
    }

    private fun unfinishedTailLength(bytes: ByteArray): Int {
        for (back in 1..minOf(3, bytes.size)) {
            val byte = bytes[bytes.size - back].toInt() and 0xFF
            if (byte and 0xC0 == 0x80) continue // continuation byte: keep looking for the lead byte
            val needed = when (byte) {
                in 0xC2..0xDF -> 2
                in 0xE0..0xEF -> 3
                in 0xF0..0xF4 -> 4
                else -> 1
            }
            return if (needed > back) back else 0
        }
        return 0
    }
}

// Number of UTF-16 units of the character starting at index.
fun String.charSizeAt(index: Int): Int =
    if (this[index].isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) 2 else 1

fun StringBuilder.deleteLastChar() {
    if (isEmpty()) return
    val pair = length >= 2 && this[length - 1].isLowSurrogate() && this[length - 2].isHighSurrogate()
    setLength(length - if (pair) 2 else 1)
}

// Terminal columns taken up by text. An approximation of wcwidth: it covers combining marks,
// CJK and emoji, but terminals disagree on the rarer cases, such as joined emoji sequences.
fun displayWidth(text: CharSequence): Int {
    var width = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        val codePoint = if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
            i++
            0x10000 + ((ch.code - 0xD800) shl 10) + (text[i].code - 0xDC00)
        } else ch.code
        width += codePointWidth(codePoint)
        i++
    }
    return width
}

private fun codePointWidth(codePoint: Int): Int = when (codePoint) {
    in 0x0300..0x036F, in 0x1AB0..0x1AFF, in 0x1DC0..0x1DFF, in 0x200B..0x200F, in 0x20D0..0x20FF,
    in 0xFE00..0xFE0F, in 0xFE20..0xFE2F, 0xFEFF, in 0xE0100..0xE01EF -> 0

    in 0x1100..0x115F, in 0x2E80..0x303E, in 0x3040..0xA4CF, in 0xAC00..0xD7A3, in 0xF900..0xFAFF,
    in 0xFE30..0xFE6F, in 0xFF00..0xFF60, in 0xFFE0..0xFFE6, in 0x1F300..0x1F64F, in 0x1F680..0x1F6FF,
    in 0x1F900..0x1F9FF, in 0x20000..0x3FFFD -> 2

    else -> 1
}

// Rows between the first row of the input and the cursor at its end. A line that exactly fills
// a row hasn't wrapped yet: terminals wait for the next character before moving down.
fun rowsAboveCursor(width: Int, columns: Int): Int = if (width <= 0) 0 else (width - 1) / columns

// A pty may report 0 columns, meaning "unknown".
fun usableColumns(reported: Int): Int = if (reported > 0) reported else DEFAULT_TERMINAL_COLUMNS
