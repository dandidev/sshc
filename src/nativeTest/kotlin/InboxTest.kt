package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When an inbox signals, what it keeps, and what it refuses. */
class InboxTest {
    private var signals = 0

    private fun inbox() = Inbox<String>({ signals++ })

    @Test
    fun `signals when something arrives`() {
        inbox().put("a")
        assertEquals(1, signals)
    }

    @Test
    fun `signals once however much arrives`() {
        val inbox = inbox()
        repeat(5) { inbox.put("x") }
        assertEquals(1, signals)
    }

    @Test
    fun `signals again after being emptied`() {
        val inbox = inbox()
        inbox.put("a")
        inbox.takeAll()
        inbox.put("b")
        assertEquals(2, signals)
    }

    @Test
    fun `something stored while the earlier items are handled is signalled and kept`() {
        val inbox = inbox()
        inbox.put("a")
        val handled = inbox.takeAll()
        inbox.put("arrived meanwhile")
        assertEquals(listOf("a"), handled)
        assertEquals(2, signals)
        assertEquals(listOf("arrived meanwhile"), inbox.takeAll())
    }

    @Test
    fun `gives items back oldest first and empties`() {
        val inbox = inbox()
        inbox.put("a")
        inbox.put("b")
        assertEquals(listOf("a", "b"), inbox.takeAll())
        assertEquals(emptyList(), inbox.takeAll())
    }

    @Test
    fun `a signal can store more without losing anything`() {
        lateinit var inbox: Inbox<String>
        inbox = Inbox({ inbox.put("from the signal") })
        inbox.put("first")
        assertEquals(listOf("first", "from the signal"), inbox.takeAll())
    }

    private fun limited() = Inbox<ByteArray>({ signals++ }, maxWeight = 10, weight = { it.size })

    @Test
    fun `refuses what would go over the limit and keeps the rest`() {
        val inbox = limited()
        assertTrue(inbox.put(ByteArray(6)))
        assertFalse(inbox.put(ByteArray(5)))
        assertTrue(inbox.put(ByteArray(4)))
        assertEquals(listOf(6, 4), inbox.takeAll().map { it.size })
    }

    @Test
    fun `emptying frees the limit`() {
        val inbox = limited()
        inbox.put(ByteArray(10))
        inbox.takeAll()
        assertTrue(inbox.put(ByteArray(10)))
    }

    @Test
    fun `a refused item alone gives no signal`() {
        assertFalse(limited().put(ByteArray(11)))
        assertEquals(0, signals)
    }
}
