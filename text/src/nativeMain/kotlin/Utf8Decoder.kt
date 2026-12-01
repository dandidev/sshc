package io.github.dandidev.sshc.text

private const val BYTE_MASK = 0xFF
private const val MAX_BYTES_BEFORE_LAST = 3

/** A UTF-8 decoder for reads that can end inside a character, which it holds back until it is complete. */
public class Utf8Decoder {
    private var pending = ByteArray(0)

    /** Returns the complete characters, holding back an unfinished one at the end of [chunk] for the next call. */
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
