package io.github.dandidev.sshc.codec

// The API of the module `codec`: the only file that declares anything public. A record is written field by field with a
// [ByteWriter] and read back in the same order with a [ByteReader]; which fields it has is its owner's to know.

private const val INITIAL_BYTES = 64
private const val BYTE_MASK = 0xff

/** Raised by [ByteReader] where the bytes end too soon or say something that can't be. */
public class DamagedBytes : Exception()

/** A growing array that numbers and byte strings are written to, little-endian. */
public class ByteWriter {
    private var bytes = ByteArray(INITIAL_BYTES)
    private var size = 0

    /** Writes the lowest byte of [value]. */
    public fun byte(value: Int) {
        reserve(1)
        bytes[size++] = value.toByte()
    }

    /** Writes [value] as one byte, 1 or 0. */
    public fun boolean(value: Boolean): Unit = byte(if (value) 1 else 0)

    /** Writes the lowest two bytes of [value]. */
    public fun short(value: Int) {
        for (shift in 0..<Short.SIZE_BITS step Byte.SIZE_BITS) byte(value shr shift)
    }

    /** Writes [value] as four bytes. */
    public fun int(value: Int) {
        for (shift in 0..<Int.SIZE_BITS step Byte.SIZE_BITS) byte(value shr shift)
    }

    /** Writes [value] as eight bytes. */
    public fun long(value: Long) {
        for (shift in 0..<Long.SIZE_BITS step Byte.SIZE_BITS) byte((value shr shift).toInt())
    }

    /** Writes the length of [value] as [int] does, then [value]. */
    public fun bytes(value: ByteArray) {
        int(value.size)
        reserve(value.size)
        value.copyInto(bytes, size)
        size += value.size
    }

    /** Returns a copy of what has been written. */
    public fun toByteArray(): ByteArray = bytes.copyOf(size)

    private fun reserve(extra: Int) {
        if (size + extra > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + extra))
    }
}

/** A reader of what a [ByteWriter] wrote, which raises [DamagedBytes] where there is not as much as asked for. */
public class ByteReader(private val bytes: ByteArray) {
    private var position = 0

    /** The number of bytes not read yet. */
    public val left: Int get() = bytes.size - position

    /** Returns the next byte, from 0 to 255. */
    public fun byte(): Int {
        if (left < 1) throw DamagedBytes()
        return bytes[position++].toInt() and BYTE_MASK
    }

    /** Returns the next byte as a Boolean; any byte but 0 and 1 is damage. */
    public fun boolean(): Boolean = when (byte()) {
        0 -> false
        1 -> true
        else -> throw DamagedBytes()
    }

    /** Returns the next two bytes as a number from 0 to 65535. */
    public fun short(): Int = (0..<Short.SIZE_BITS step Byte.SIZE_BITS).fold(0) { acc, shift -> acc or (byte() shl shift) }

    /** Returns the next four bytes as a number. */
    public fun int(): Int = (0..<Int.SIZE_BITS step Byte.SIZE_BITS).fold(0) { acc, shift -> acc or (byte() shl shift) }

    /** Returns the next eight bytes as a number. */
    public fun long(): Long = (0..<Long.SIZE_BITS step Byte.SIZE_BITS).fold(0L) { acc, shift -> acc or (byte().toLong() shl shift) }

    /** Reads a length, then that many bytes; a length over [maxBytes] is damage. */
    public fun bytes(maxBytes: Int = Int.MAX_VALUE): ByteArray {
        val length = int()
        if (length < 0 || length > maxBytes || length > left) throw DamagedBytes()
        return bytes.copyOfRange(position, position + length).also { position += length }
    }
}
