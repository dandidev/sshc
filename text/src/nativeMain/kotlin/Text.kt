package io.github.dandidev.sshc.text

import io.github.dandidev.sshc.text.internal.Characters
import io.github.dandidev.sshc.text.internal.DisplayText
import io.github.dandidev.sshc.text.internal.Utf8

private const val ESCAPE = '\\'
private const val BYTE_MASK = 0xFF
private const val HEX_RADIX = 16
private const val MAX_BYTES_BEFORE_LAST = 3

/**
 * Text, whether a person's or the program's, and everything the program needs to know of it: how it is written as
 * bytes, what a character of it is and whether it may be shown. One that came from outside, as bytes, is kept byte
 * for byte and untrusted, so that whoever shows it decides what to make of bytes that aren't text. Two are equal when
 * their bytes are. A value, so it can be shared and never changes.
 */
public class Text private constructor(
    private val bytes: ByteArray,
    private val string: String,
    private val isLossy: Boolean,
) {
    /**
     * Whether every character shows: none may act on a terminal, none is invisible on its own, such as a zero-width
     * space, a soft hyphen or a direction mark, none is half of a surrogate pair, and no byte was lost. A text made of a
     * string that holds the replacement character counts as one that lost a byte, as it can't be told apart.
     */
    public val isShown: Boolean get() = !isLossy && DisplayText.isVisible(string)

    /** How many characters it holds, a surrogate pair, such as most emoji, counting as one. */
    public val length: Int get() = Characters.count(string)

    /** Its characters, each one as text, a surrogate pair together. */
    public val characters: List<String>
        get() = buildList {
            var start = 0
            while (start < string.length) {
                val end = Characters.endAt(string, start)
                add(string.substring(start, end))
                start = end
            }
        }

    /** Returns the text without what may not be shown, as control characters and line separators, and without half a pair. */
    public fun displayable(): Text =
        of(characters.filter { it.length == 2 || (!it[0].isSurrogate() && DisplayText.isDisplayable(it[0])) }.joinToString(""))

    /**
     * Returns the text in a form a text file and a terminal can hold without losing a byte: each character that shows
     * is kept as it is, and every byte of one that doesn't, of what isn't UTF-8, of the escape character itself and of
     * the [delimiter], if there is one, is written as `\xNN`, so that the result can't end a quote made with the
     * [delimiter] or fake an escape.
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

    /** Returns a copy of the bytes the text is written as. */
    public fun toBytes(): ByteArray = bytes.copyOf()

    /** Returns the text as a string, with a replacement character for each byte that wasn't UTF-8. */
    override fun toString(): String = string

    override fun equals(other: Any?): Boolean = other is Text && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    public companion object {
        /** Returns the text that [bytes], which came from outside, spell; they are copied. */
        public fun ofBytes(bytes: ByteArray): Text =
            Text(bytes.copyOf(), Utf8.decode(bytes), isLossy = !Utf8.isWellFormed(bytes))

        /** Returns the text that [string] is. */
        public fun of(string: String): Text =
            Text(string.encodeToByteArray(), string, isLossy = Utf8.isLossy(string))

        /**
         * Returns the index past the character that starts at [start] of [text], a surrogate pair together, for whoever
         * walks a text on a path too busy to make the list of its [characters].
         */
        public fun characterEndAt(text: CharSequence, start: Int): Int = Characters.endAt(text, start)

        /** Whether [ch] may be shown at all: false for control characters, line separators and direction overrides. */
        public fun isDisplayable(ch: Char): Boolean = DisplayText.isDisplayable(ch)
    }

    /**
     * Text that arrives in pieces as bytes, such as what a person types: a read can end inside a character, which the
     * stream holds back until it is complete. Whoever reads uses one stream for one source.
     */
    public class Stream {
        private var pending = ByteArray(0)

        /** Returns the complete characters of what has come, holding back an unfinished one at the end of [chunk] for the next call. */
        public fun decode(chunk: ByteArray): String {
            val bytes = pending + chunk
            val complete = bytes.size - unfinishedTailLength(bytes)
            pending = bytes.copyOfRange(complete, bytes.size)
            return bytes.decodeToString(0, complete)
        }

        private fun unfinishedTailLength(bytes: ByteArray): Int {
            for (back in 1..minOf(MAX_BYTES_BEFORE_LAST, bytes.size)) {
                val byte = bytes[bytes.size - back].toInt() and BYTE_MASK
                if (Utf8.isContinuation(byte)) continue
                return if (Utf8.lengthLedBy(byte) > back) back else 0
            }
            return 0
        }
    }
}

// One character, decoded from one UTF-8 sequence.
private fun isShown(character: String, delimiter: Char?): Boolean =
    DisplayText.isVisible(character) && character != ESCAPE.toString() && character != delimiter?.toString()

private fun hex(byte: Byte): String = (byte.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')
