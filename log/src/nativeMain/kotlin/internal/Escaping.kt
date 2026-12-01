package io.github.dandidev.sshc.log.internal

import io.github.dandidev.sshc.text.DisplayText.isVisible
import io.github.dandidev.sshc.text.Utf8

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
        val length = Utf8.sequenceLengthAt(bytes, start)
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
