package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When a stub signals, what it keeps, and what it refuses. */
class StubTest {
    private var signals = 0

    private fun stub() = Stub<String>({ signals++ })

    @Test
    fun `signals when something arrives`() {
        stub().put("a")
        assertEquals(1, signals)
    }

    @Test
    fun `signals once however much arrives`() {
        val stub = stub()
        repeat(5) { stub.put("x") }
        assertEquals(1, signals)
    }

    @Test
    fun `signals again after being emptied`() {
        val stub = stub()
        stub.put("a")
        stub.takeAll()
        stub.put("b")
        assertEquals(2, signals)
    }

    @Test
    fun `something stored while the earlier items are handled is signalled and kept`() {
        val stub = stub()
        stub.put("a")
        val handled = stub.takeAll()
        stub.put("arrived meanwhile")
        assertEquals(listOf("a"), handled)
        assertEquals(2, signals)
        assertEquals(listOf("arrived meanwhile"), stub.takeAll())
    }

    @Test
    fun `gives items back oldest first and empties`() {
        val stub = stub()
        stub.put("a")
        stub.put("b")
        assertEquals(listOf("a", "b"), stub.takeAll())
        assertEquals(emptyList(), stub.takeAll())
    }

    @Test
    fun `a signal can store more without losing anything`() {
        lateinit var stub: Stub<String>
        stub = Stub({ stub.put("from the signal") })
        stub.put("first")
        assertEquals(listOf("first", "from the signal"), stub.takeAll())
    }

    private fun limited() = Stub<ByteArray>({ signals++ }, maxWeight = 10, weight = { it.size })

    @Test
    fun `refuses what would go over the limit and keeps the rest`() {
        val stub = limited()
        assertTrue(stub.put(ByteArray(6)))
        assertFalse(stub.put(ByteArray(5)))
        assertTrue(stub.put(ByteArray(4)))
        assertEquals(listOf(6, 4), stub.takeAll().map { it.size })
    }

    @Test
    fun `emptying frees the limit`() {
        val stub = limited()
        stub.put(ByteArray(10))
        stub.takeAll()
        assertTrue(stub.put(ByteArray(10)))
    }

    @Test
    fun `a refused item alone gives no signal`() {
        assertFalse(limited().put(ByteArray(11)))
        assertEquals(0, signals)
    }
}
