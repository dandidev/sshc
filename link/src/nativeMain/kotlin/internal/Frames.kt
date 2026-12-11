package io.github.dandidev.sshc.link.internal

/** The most bytes one packet on the wire may hold, sealed; a length over it means a damaged or hostile connection. */
internal const val MAX_FRAME_BYTES = 16 * 1024 * 1024

/** The most bytes one packet may hold before it is sealed. */
internal const val MAX_PACKET_BYTES = MAX_FRAME_BYTES - MAC_BYTES

/** The size of a node's number in a greeting. */
internal const val NODE_NUMBER_BYTES = 8

/** The size of a greeting: the dialer's number and the number it draws for the connection. */
internal const val GREETING_BYTES = NODE_NUMBER_BYTES + NONCE_BYTES

/**
 * The most bytes a packet may hold while the cluster's key isn't proved: the longest of what is said before is a
 * greeting, so a connection that says more costs memory for nothing.
 */
internal const val MAX_UNPROVEN_FRAME_BYTES = GREETING_BYTES

/** How many packets a connection says before its proof is done, the proof itself included: a number, and a proof. */
internal const val UNPROVEN_FRAMES = 2

private const val LENGTH_BYTES = 4
private const val BYTE_MASK = 0xff
private const val BITS_PER_BYTE = 8

/** Returns a node's number as it is written on the wire: [NODE_NUMBER_BYTES] bytes, little-endian. */
internal fun Long.toNodeBytes(): ByteArray = ByteArray(NODE_NUMBER_BYTES) { i -> (this shr (i * BITS_PER_BYTE)).toByte() }

/** Raised by [FrameReader] where a packet says it is longer than it may be. */
internal class FrameTooLong : Exception()

/** Returns [bytes] as a packet on the wire: its length in four bytes, then the bytes. */
internal fun encodeFrame(bytes: ByteArray): ByteArray {
    val frame = ByteArray(LENGTH_BYTES + bytes.size)
    for (i in 0..<LENGTH_BYTES) frame[i] = (bytes.size shr (i * BITS_PER_BYTE)).toByte()
    bytes.copyInto(frame, LENGTH_BYTES)
    return frame
}

/**
 * Cuts what arrives in pieces into the packets it holds. The first [unprovenFrames] packets may hold at most
 * [MAX_UNPROVEN_FRAME_BYTES]; the packets after them, which the proof has opened the way for, [MAX_FRAME_BYTES].
 */
internal class FrameReader(private val unprovenFrames: Int = 0) {
    private var buffer = ByteArray(INITIAL_BYTES)
    private var size = 0
    private var framesCut = 0

    /** Adds [chunk] and returns the packets that are whole now, which may be none; fails if one is too long. */
    fun feed(chunk: ByteArray): List<ByteArray> {
        if (size + chunk.size > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + chunk.size))
        chunk.copyInto(buffer, size)
        size += chunk.size
        val frames = ArrayList<ByteArray>()
        var position = 0
        while (size - position >= LENGTH_BYTES) {
            var length = 0
            for (i in 0..<LENGTH_BYTES) length = length or ((buffer[position + i].toInt() and BYTE_MASK) shl (i * BITS_PER_BYTE))
            if (length < 0 || length > (if (framesCut < unprovenFrames) MAX_UNPROVEN_FRAME_BYTES else MAX_FRAME_BYTES)) throw FrameTooLong()
            if (size - position - LENGTH_BYTES < length) break
            frames += buffer.copyOfRange(position + LENGTH_BYTES, position + LENGTH_BYTES + length)
            position += LENGTH_BYTES + length
            framesCut++
        }
        if (position > 0) {
            buffer.copyInto(buffer, 0, position, size)
            size -= position
        }
        return frames
    }

    private companion object {
        const val INITIAL_BYTES = 4096
    }
}
