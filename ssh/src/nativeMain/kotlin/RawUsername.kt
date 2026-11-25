package io.github.dandidev.sshc.ssh

/**
 * An SSH user name as the client sent it, byte for byte and untrusted, so that whoever shows it decides what to make
 * of bytes that aren't text. Two are equal when their bytes are.
 */
public class RawUsername(bytes: ByteArray) {
    private val bytes = bytes.copyOf()

    /** Returns a copy of the bytes the client sent. */
    public fun toBytes(): ByteArray = bytes.copyOf()

    /** Returns the name as UTF-8 text, with a replacement character for each byte that isn't. */
    public fun toText(): String = bytes.decodeToString()

    override fun equals(other: Any?): Boolean = other is RawUsername && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = toText()
}
