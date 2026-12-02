package io.github.dandidev.sshc.text.internal

private const val BYTE_MASK = 0xFF
private val CONTINUATION_BYTES = 0x80..0xBF
private const val REPLACEMENT_CHARACTER = '\uFFFD' // what a byte that isn't UTF-8 becomes

/** How UTF-8 writes text as bytes: which sequences are well formed, and what becomes of a byte that is in none. */
internal object Utf8 {
    /** Returns [bytes] as text, with a replacement character for what isn't UTF-8. */
    fun decode(bytes: ByteArray): String = bytes.decodeToString()

    /**
     * Whether [text] holds the replacement character [decode] writes for what isn't UTF-8, so that bytes may be lost
     * in it; a text that had that character to begin with counts too.
     */
    fun isLossy(text: String): Boolean = REPLACEMENT_CHARACTER in text

    /** Whether every byte of [bytes] is part of a well-formed sequence, so that decoding them loses none. */
    fun isWellFormed(bytes: ByteArray): Boolean {
        var start = 0
        while (start < bytes.size) {
            val length = sequenceLengthAt(bytes, start)
            if (length == 0) return false
            start += length
        }
        return true
    }

    /**
     * Returns the length of the well-formed sequence at [start] of [bytes], or 0 if there is none: by the ranges of
     * RFC 3629, so that an overlong form, a surrogate, a code point above U+10FFFF and a cut-off sequence are bytes,
     * not text.
     */
    fun sequenceLengthAt(bytes: ByteArray, start: Int): Int {
        val lead = bytes[start].toInt() and BYTE_MASK
        val length = lengthLedBy(lead)
        if (length <= 1) return length
        if (start + length > bytes.size) return 0
        if ((bytes[start + 1].toInt() and BYTE_MASK) !in secondBytesAfter(lead)) return 0
        for (index in start + 2 until start + length) {
            if ((bytes[index].toInt() and BYTE_MASK) !in CONTINUATION_BYTES) return 0
        }
        return length
    }

    // The length of a sequence that starts with the byte [lead], or 0 if none starts with it.
    fun lengthLedBy(lead: Int): Int = when (lead) {
        in 0x00..0x7F -> 1
        in 0xC2..0xDF -> 2
        in 0xE0..0xEF -> 3
        in 0xF0..0xF4 -> 4
        else -> 0
    }

    fun isContinuation(byte: Int): Boolean = byte in CONTINUATION_BYTES

    // Narrower than a continuation after the leads that could otherwise start an overlong form, a surrogate or a code
    // point above U+10FFFF.
    private fun secondBytesAfter(lead: Int): IntRange = when (lead) {
        0xE0 -> 0xA0..0xBF
        0xED -> 0x80..0x9F
        0xF0 -> 0x90..0xBF
        0xF4 -> 0x80..0x8F
        else -> CONTINUATION_BYTES
    }
}
