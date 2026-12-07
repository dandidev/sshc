package io.github.dandidev.sshc.raft.internal

// The bytes of the files on disk and of a message between two nodes: little-endian numbers and length-prefixed byte
// strings.

/** Raised by [ByteReader] where the bytes end too soon or say something that can't be. */
internal class DamagedBytes : Exception()

/** Writes numbers and byte strings to a growing array. */
internal class ByteWriter {
    private var bytes = ByteArray(INITIAL_BYTES)
    private var size = 0

    fun byte(value: Int) {
        reserve(1)
        bytes[size++] = value.toByte()
    }

    fun boolean(value: Boolean) = byte(if (value) 1 else 0)

    fun short(value: Int) {
        for (shift in 0..<Short.SIZE_BITS step Byte.SIZE_BITS) byte(value shr shift)
    }

    fun int(value: Int) {
        for (shift in 0..<Int.SIZE_BITS step Byte.SIZE_BITS) byte(value shr shift)
    }

    fun long(value: Long) {
        for (shift in 0..<Long.SIZE_BITS step Byte.SIZE_BITS) byte((value shr shift).toInt())
    }

    fun bytes(value: ByteArray) {
        int(value.size)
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

    fun boolean(): Boolean = when (byte()) {
        0 -> false
        1 -> true
        else -> throw DamagedBytes()
    }

    fun short(): Int = (0..<Short.SIZE_BITS step Byte.SIZE_BITS).fold(0) { acc, shift -> acc or (byte() shl shift) }

    fun int(): Int = (0..<Int.SIZE_BITS step Byte.SIZE_BITS).fold(0) { acc, shift -> acc or (byte() shl shift) }

    fun long(): Long = (0..<Long.SIZE_BITS step Byte.SIZE_BITS).fold(0L) { acc, shift -> acc or (byte().toLong() shl shift) }

    fun bytes(): ByteArray {
        val length = int()
        if (length < 0 || length > left) throw DamagedBytes()
        return bytes.copyOfRange(position, position + length).also { position += length }
    }

    private companion object {
        const val BYTE_MASK = 0xff
    }
}
