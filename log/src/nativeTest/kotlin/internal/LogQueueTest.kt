package io.github.dandidev.sshc.log.internal

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class LogQueueTest {
    private val queue = LogQueue()

    private fun drained(): List<String> {
        val lines = mutableListOf<String>()
        queue.close()
        runBlocking { queue.drain { lines += it } }
        return lines
    }

    @Test
    fun `lines are given out in order and the drain ends after the close`() {
        queue.queue("first")
        queue.queue("second")
        assertEquals(listOf("first", "second"), drained())
    }

    @Test
    fun `a stalled output loses the oldest lines only`() {
        (1..1500).forEach { queue.queue("line$it") }
        val lines = drained()
        assertEquals(1024, lines.size)
        assertEquals("line477", lines.first())
        assertEquals("line1500", lines.last())
    }

    @Test
    fun `taking the waiting lines empties the queue`() {
        queue.queue("first")
        queue.queue("second")
        assertEquals(listOf("first", "second"), queue.takeQueued())
        assertEquals(emptyList(), queue.takeQueued())
    }

    @Test
    fun `a line queued after the close is not kept`() {
        queue.close()
        queue.queue("late")
        assertEquals(emptyList(), drained())
    }
}
