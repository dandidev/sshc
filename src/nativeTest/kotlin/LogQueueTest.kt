package io.github.dandidev.sshc

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** What ends up in the log, and what happens when nobody reads it. */
class LogQueueTest {
    private fun written(feed: (LogQueue) -> Unit): List<String> {
        val lines = mutableListOf<String>()
        val queue = LogQueue(output = { lines += it })
        feed(queue)
        queue.close()
        runBlocking { queue.drain() }
        return lines
    }

    @Test
    fun `lines arrive in order`() = assertEquals(
        listOf("first", "second"),
        written {
            it.enqueue("first")
            it.enqueue("second")
        },
    )

    @Test
    fun `control characters are removed`() =
        assertEquals(listOf("[2Jevil"), written { it.enqueue("\u001b[2J\u0007evil\r\n") })

    @Test
    fun `a stalled output loses the oldest lines only`() {
        val lines = written { queue -> (1..1500).forEach { queue.enqueue("line$it") } }
        assertEquals(1024, lines.size)
        assertEquals("line477", lines.first())
        assertEquals("line1500", lines.last())
    }

    @Test
    fun `a log field cannot add fields`() = assertEquals("a_b", toLogField("a;b"))
}
