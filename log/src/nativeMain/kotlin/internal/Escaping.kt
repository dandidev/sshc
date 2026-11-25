package io.github.dandidev.sshc.log.internal

import io.github.dandidev.sshc.terminal.DisplayText.isVisible

internal const val QUOTE = '\''
private const val ESCAPE = '\\'
private const val BYTE_MASK = 0xff
private const val HEX_RADIX = 16

/**
 * Returns [bytes], as a client sent them, in a form a text file and a terminal can hold without losing a byte: each
 * character that shows is kept as it is, and every byte of one that is dangerous or invisible, of what isn't UTF-8,
 * of the [QUOTE] and of the escape character itself is written as `\xNN`. What shows and what is dangerous is the
 * `DisplayText` rule.
 */
internal fun escaped(bytes: ByteArray): String = buildString {
    var start = 0
    while (start < bytes.size) {
        val length = utf8LengthAt(bytes, start)
        val text = if (length > 0) bytes.decodeToString(start, start + length) else null
        if (text != null && isShown(text)) append(text)
        else for (index in start until start + maxOf(length, 1)) append("\\x${hex(bytes[index])}")
        start += maxOf(length, 1)
    }
}

// One character, decoded from one UTF-8 sequence.
private fun isShown(character: String): Boolean =
    isVisible(character) && character != ESCAPE.toString() && character != QUOTE.toString()

private fun hex(byte: Byte): String = (byte.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')

// The length of the well-formed UTF-8 sequence at [start], or 0 if there is none: the ranges of RFC 3629, so that an
// overlong form, a surrogate, a code point above U+10FFFF and a cut-off sequence are bytes, not text.
private fun utf8LengthAt(bytes: ByteArray, start: Int): Int {
    val lead = bytes[start].toInt() and BYTE_MASK
    val (length, secondRange) = when (lead) {
        in 0x00..0x7F -> return 1
        in 0xC2..0xDF -> 2 to 0x80..0xBF
        0xE0 -> 3 to 0xA0..0xBF
        in 0xE1..0xEC, 0xEE, 0xEF -> 3 to 0x80..0xBF
        0xED -> 3 to 0x80..0x9F
        0xF0 -> 4 to 0x90..0xBF
        in 0xF1..0xF3 -> 4 to 0x80..0xBF
        0xF4 -> 4 to 0x80..0x8F
        else -> return 0
    }
    if (start + length > bytes.size) return 0
    if ((bytes[start + 1].toInt() and BYTE_MASK) !in secondRange) return 0
    for (index in start + 2 until start + length) {
        if ((bytes[index].toInt() and BYTE_MASK) !in 0x80..0xBF) return 0
    }
    return length
}
