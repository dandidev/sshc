package io.github.dandidev.sshc.link

import io.github.dandidev.sshc.link.internal.FrameReader
import io.github.dandidev.sshc.link.internal.FrameTooLong
import io.github.dandidev.sshc.link.internal.MAX_FRAME_BYTES
import io.github.dandidev.sshc.link.internal.MAX_UNPROVEN_FRAME_BYTES
import io.github.dandidev.sshc.link.internal.UNPROVEN_FRAMES
import io.github.dandidev.sshc.link.internal.encodeFrame
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The packets on the wire: what is framed is cut out again, however it arrives. */
class FramesTest {
    @Test
    fun `packets that arrive together are cut apart`() {
        val reader = FrameReader()
        val frames = reader.feed(encodeFrame(byteArrayOf(1, 2)) + encodeFrame(byteArrayOf()) + encodeFrame(byteArrayOf(3)))
        assertEquals(3, frames.size)
        assertContentEquals(byteArrayOf(1, 2), frames[0])
        assertContentEquals(byteArrayOf(), frames[1])
        assertContentEquals(byteArrayOf(3), frames[2])
    }

    @Test
    fun `a packet that arrives a byte at a time comes out once it is whole`() {
        val reader = FrameReader()
        val wire = encodeFrame(ByteArray(300) { it.toByte() })
        val out = wire.dropLast(1).flatMap { reader.feed(byteArrayOf(it)) }
        assertTrue(out.isEmpty())
        val last = reader.feed(byteArrayOf(wire.last()))
        assertContentEquals(ByteArray(300) { it.toByte() }, last.single())
    }

    @Test
    fun `what follows a whole packet is kept for the next one`() {
        val reader = FrameReader()
        val second = encodeFrame(byteArrayOf(9, 9, 9))
        assertEquals(1, reader.feed(encodeFrame(byteArrayOf(1)) + second.copyOf(5)).size)
        assertContentEquals(byteArrayOf(9, 9, 9), reader.feed(second.copyOfRange(5, second.size)).single())
    }

    @Test
    fun `a length over the limit is refused`() {
        assertFailsWith<FrameTooLong> { FrameReader().feed(byteArrayOf(0, 0, 0, 0x40)) }
        assertFailsWith<FrameTooLong> { FrameReader().feed(byteArrayOf(-1, -1, -1, -1)) }
        val atLimit = MAX_FRAME_BYTES
        assertTrue(FrameReader().feed(byteArrayOf(atLimit.toByte(), (atLimit shr 8).toByte(), (atLimit shr 16).toByte(), (atLimit shr 24).toByte())).isEmpty())
    }

    @Test
    fun `only the first packets of a reader that waits for a proof are limited to a greeting`() {
        assertFailsWith<FrameTooLong> { FrameReader(UNPROVEN_FRAMES).feed(encodeFrame(ByteArray(MAX_UNPROVEN_FRAME_BYTES + 1))) }
        val reader = FrameReader(UNPROVEN_FRAMES)
        val short = ByteArray(MAX_UNPROVEN_FRAME_BYTES)
        val long = ByteArray(MAX_UNPROVEN_FRAME_BYTES * 10)
        assertEquals(listOf(32, 32, 320), reader.feed(encodeFrame(short) + encodeFrame(short) + encodeFrame(long)).map { it.size })
    }
}
