package io.github.dandidev.sshc.terminal.internal

private const val BYTE_MASK = 0xFF
private const val CONTINUATION_MASK = 0xC0
private const val CONTINUATION_BITS = 0x80
private const val MAX_BYTES_BEFORE_LAST = 3
private val TWO_BYTE_LEADS = 0xC2..0xDF
private val THREE_BYTE_LEADS = 0xE0..0xEF
private val FOUR_BYTE_LEADS = 0xF0..0xF4

/** A UTF-8 decoder for reads that can end inside a character, which it holds back until it is complete. */
internal class Utf8Decoder {
    private var pending = ByteArray(0)

    /** Returns the complete characters, holding back an unfinished one at the end of [chunk] for the next call. */
    fun decode(chunk: ByteArray): String {
        val bytes = pending + chunk
        val complete = bytes.size - unfinishedTailLength(bytes)
        pending = bytes.copyOfRange(complete, bytes.size)
        return bytes.decodeToString(0, complete)
    }

    private fun unfinishedTailLength(bytes: ByteArray): Int {
        for (back in 1..minOf(MAX_BYTES_BEFORE_LAST, bytes.size)) {
            val byte = bytes[bytes.size - back].toInt() and BYTE_MASK
            if (byte and CONTINUATION_MASK == CONTINUATION_BITS) continue
            val needed = when (byte) {
                in TWO_BYTE_LEADS -> 2
                in THREE_BYTE_LEADS -> 3
                in FOUR_BYTE_LEADS -> 4
                else -> 1
            }
            return if (needed > back) back else 0
        }
        return 0
    }
}
