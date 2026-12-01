package io.github.dandidev.sshc.text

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

    override fun equals(other: Any?): Boolean = other is RawText && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = toText()
}
