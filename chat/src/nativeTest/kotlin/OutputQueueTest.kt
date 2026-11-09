package io.github.dandidev.sshc.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How queued output goes out through a channel whose window may be full, or which may fail. */
class OutputQueueTest {
    private val queue = OutputQueue()
    private val channel = FakeSshChannel()

    @Test
    fun `everything is sent when the window has room`() {
        queue.enqueue("hello ")
        queue.enqueue("world")
        assertTrue(queue.trySendTo(channel))
        assertEquals("hello world", channel.takeSentText())
        assertEquals(0, queue.unsentBytes)
    }

    @Test
    fun `what does not fit the window waits for a later send`() {
        queue.enqueue("abcdef")
        channel.windowBytes = 4
        assertTrue(queue.trySendTo(channel))
        assertEquals("abcd", channel.takeSentText())
        assertEquals(2, queue.unsentBytes)
        channel.windowBytes = 10
        assertTrue(queue.trySendTo(channel))
        assertEquals("ef", channel.takeSentText())
    }

    @Test
    fun `a failed channel is reported and the output is kept`() {
        queue.enqueue("abc")
        channel.isFailed = true
        assertFalse(queue.trySendTo(channel))
        assertEquals(3, queue.unsentBytes)
    }

    @Test
    fun `output queued while sending goes out in the same send`() {
        queue.enqueue("first ")
        var isQueuedOnce = false
        channel.onSend = {
            if (!isQueuedOnce) queue.enqueue("second")
            isQueuedOnce = true
        }
        assertTrue(queue.trySendTo(channel))
        assertEquals("first second", channel.takeSentText())
    }

    @Test
    fun `waiting output is counted in bytes`() {
        queue.enqueue("é")
        assertEquals(2, queue.unsentBytes)
    }
}
