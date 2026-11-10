package io.github.dandidev.sshc.ssh.internal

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
        inbox().tryPut("a")
        assertEquals(1, signals)
    }

    @Test
    fun `signals once however much arrives`() {
        val inbox = inbox()
        repeat(5) { inbox.tryPut("x") }
        assertEquals(1, signals)
    }

    @Test
    fun `signals again after being emptied`() {
        val inbox = inbox()
        inbox.tryPut("a")
        inbox.takeAll()
        inbox.tryPut("b")
        assertEquals(2, signals)
    }

    @Test
    fun `something stored while the earlier items are handled is signalled and kept`() {
        val inbox = inbox()
        inbox.tryPut("a")
        val handled = inbox.takeAll()
        inbox.tryPut("arrived meanwhile")
        assertEquals(listOf("a"), handled)
        assertEquals(2, signals)
        assertEquals(listOf("arrived meanwhile"), inbox.takeAll())
    }

    @Test
    fun `gives items back oldest first and empties`() {
        val inbox = inbox()
        inbox.tryPut("a")
        inbox.tryPut("b")
        assertEquals(listOf("a", "b"), inbox.takeAll())
        assertEquals(emptyList(), inbox.takeAll())
    }

    @Test
    fun `a signal can store more without losing anything`() {
        lateinit var inbox: Inbox<String>
        inbox = Inbox({ inbox.tryPut("from the signal") })
        inbox.tryPut("first")
        assertEquals(listOf("first", "from the signal"), inbox.takeAll())
    }

    private fun limited() = Inbox<ByteArray>({ signals++ }, maxWeight = 10, weight = { it.size })

    @Test
    fun `refuses what would go over the limit and keeps the rest`() {
        val inbox = limited()
        assertTrue(inbox.tryPut(ByteArray(6)))
        assertFalse(inbox.tryPut(ByteArray(5)))
        assertTrue(inbox.tryPut(ByteArray(4)))
        assertEquals(listOf(6, 4), inbox.takeAll().map { it.size })
    }

    @Test
    fun `emptying frees the limit`() {
        val inbox = limited()
        inbox.tryPut(ByteArray(10))
        inbox.takeAll()
        assertTrue(inbox.tryPut(ByteArray(10)))
    }

    @Test
    fun `a refused item alone gives no signal`() {
        assertFalse(limited().tryPut(ByteArray(11)))
        assertEquals(0, signals)
    }
}
