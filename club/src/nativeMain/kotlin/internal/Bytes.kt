package io.github.dandidev.sshc.club.internal

/** Raised by [ByteReader] where the bytes end too soon or say something that can't be. */
internal class DamagedBytes : Exception()

/** Writes numbers and byte strings, little-endian, to a growing array. */
internal class ByteWriter {
    private var bytes = ByteArray(INITIAL_BYTES)
    private var size = 0

    fun byte(value: Int) {
        reserve(1)
        bytes[size++] = value.toByte()
    }

    fun long(value: Long) {
        for (shift in 0..<Long.SIZE_BITS step Byte.SIZE_BITS) byte((value shr shift).toInt())
    }

    /** Writes the length of [value], then [value]. */
    fun bytes(value: ByteArray) {
        for (shift in 0..<Int.SIZE_BITS step Byte.SIZE_BITS) byte(value.size shr shift)
        reserve(value.size)
        value.copyInto(bytes, size)
        size += value.size
    }

    fun toByteArray(): ByteArray = bytes.copyOf(size)

    private fun reserve(extra: Int) {
        if (size + extra > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + extra))
    }

    private companion object {
        const val INITIAL_BYTES = 64
    }
}

/** Reads what [ByteWriter] wrote, and raises [DamagedBytes] where there is not as much as asked for. */
internal class ByteReader(private val bytes: ByteArray) {
    private var position = 0

    /** How many bytes are left. */
    val left: Int get() = bytes.size - position

    fun byte(): Int {
        if (left < 1) throw DamagedBytes()
        return bytes[position++].toInt() and BYTE_MASK
    }

    fun long(): Long = (0..<Long.SIZE_BITS step Byte.SIZE_BITS).fold(0L) { acc, shift -> acc or (byte().toLong() shl shift) }

    /** Reads a length, then that many bytes, of at most [maxBytes]. */
    fun bytes(maxBytes: Int): ByteArray {
        val length = (0..<Int.SIZE_BITS step Byte.SIZE_BITS).fold(0) { acc, shift -> acc or (byte() shl shift) }
        if (length < 0 || length > maxBytes || length > left) throw DamagedBytes()
        return bytes.copyOfRange(position, position + length).also { position += length }
    }

    private companion object {
        const val BYTE_MASK = 0xff
    }
}
