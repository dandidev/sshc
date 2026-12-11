package io.github.dandidev.sshc.codec

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The bytes of a record: what is written is read back, and too little is refused. */
class CodecTest {
    @Test
    fun `what is written is read back`() {
        val writer = ByteWriter()
        writer.byte(200)
        writer.boolean(true)
        writer.short(65_000)
        writer.int(-5)
        writer.long(Long.MIN_VALUE + 7)
        writer.bytes(byteArrayOf(1, 2, 3))
        writer.bytes(ByteArray(300) { it.toByte() })
        val reader = ByteReader(writer.toByteArray())
        assertEquals(200, reader.byte())
        assertTrue(reader.boolean())
        assertEquals(65_000, reader.short())
        assertEquals(-5, reader.int())
        assertEquals(Long.MIN_VALUE + 7, reader.long())
        assertContentEquals(byteArrayOf(1, 2, 3), reader.bytes())
        assertContentEquals(ByteArray(300) { it.toByte() }, reader.bytes())
        assertEquals(0, reader.left)
    }

    @Test
    fun `bytes that end too soon or say too much are refused`() {
        assertFailsWith<DamagedBytes> { ByteReader(byteArrayOf(1, 2)).long() }
        assertFailsWith<DamagedBytes> { ByteReader(byteArrayOf(9, 0, 0, 0, 1)).bytes() }
        assertFailsWith<DamagedBytes> { ByteReader(byteArrayOf(-1, -1, -1, -1)).bytes() }
        assertFailsWith<DamagedBytes> { ByteReader(byteArrayOf(2)).boolean() }
        assertFalse(ByteReader(byteArrayOf(0)).boolean())
    }

    @Test
    fun `a byte string over the most asked for is refused`() {
        val written = ByteWriter().apply { bytes(byteArrayOf(1, 2, 3)) }.toByteArray()
        assertFailsWith<DamagedBytes> { ByteReader(written).bytes(maxBytes = 2) }
        assertContentEquals(byteArrayOf(1, 2, 3), ByteReader(written).bytes(maxBytes = 3))
    }
}
