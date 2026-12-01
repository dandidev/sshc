package io.github.dandidev.sshc.text

import io.github.dandidev.sshc.text.DisplayText.isVisible

private const val ESCAPE = '\\'
private const val BYTE_MASK = 0xFF
private const val HEX_RADIX = 16

/**
 * Text as it came from outside, byte for byte and untrusted, so that whoever shows it decides what to make of bytes
 * that aren't text. Two are equal when their bytes are.
 */
public class RawText(bytes: ByteArray) {
    private val bytes = bytes.copyOf()

    /** Returns a copy of the bytes that came. */
    public fun toBytes(): ByteArray = bytes.copyOf()

    /** Returns the text, as [Utf8.decode] makes it of the bytes that came. */
    public fun toText(): String = Utf8.decode(bytes)

    /**
     * Returns the text in a form a text file and a terminal can hold without losing a byte: each character that shows,
     * by the rule of [DisplayText], is kept as it is, and every byte of one that doesn't, of what isn't UTF-8, of the
     * escape character itself and of the [delimiter], if there is one, is written as `\xNN`, so that the result can't
     * end a quote made with the [delimiter] or fake an escape.
     */
    public fun escaped(delimiter: Char? = null): String = buildString {
        var start = 0
        while (start < bytes.size) {
            val length = Utf8.sequenceLengthAt(bytes, start)
            val character = if (length > 0) bytes.decodeToString(start, start + length) else null
            if (character != null && isShown(character, delimiter)) append(character)
            else for (index in start until start + maxOf(length, 1)) append("\\x${hex(bytes[index])}")
            start += maxOf(length, 1)
        }
    }

    override fun equals(other: Any?): Boolean = other is RawText && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = toText()
}

// One character, decoded from one UTF-8 sequence.
private fun isShown(character: String, delimiter: Char?): Boolean =
    isVisible(character) && character != ESCAPE.toString() && character != delimiter?.toString()

private fun hex(byte: Byte): String = (byte.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')
