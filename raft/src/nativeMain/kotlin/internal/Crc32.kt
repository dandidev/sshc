package io.github.dandidev.sshc.raft.internal

/** The CRC-32 of bytes, which tells a record that was written whole from one that was cut short or damaged. */
internal object Crc32 {
    private const val POLYNOMIAL = 0xEDB88320.toInt()
    private const val TABLE_SIZE = 256
    private const val BITS = 8

    private val table = IntArray(TABLE_SIZE) { index ->
        (0..<BITS).fold(index) { crc, _ -> if (crc and 1 != 0) (crc ushr 1) xor POLYNOMIAL else crc ushr 1 }
    }

    /** Returns the checksum of [bytes] from [from] up to [until]. */
    fun of(bytes: ByteArray, from: Int = 0, until: Int = bytes.size): Int {
        var crc = -1
        for (i in from..<until) crc = table[(crc xor bytes[i].toInt()) and 0xff] xor (crc ushr BITS)
        return crc.inv()
    }
}
