package io.github.dandidev.sshc

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** What ends up in the log, and what happens when nobody reads it. */
class LogTest {
    private fun written(feed: (Log) -> Unit): List<String> {
        val lines = mutableListOf<String>()
        val log = Log(output = { lines += it })
        feed(log)
        log.close()
        runBlocking { log.run() }
        return lines
    }

    @Test
    fun `lines arrive in order`() = assertEquals(
        listOf("first", "second"),
        written {
            it.write("first")
            it.write("second")
        },
    )

    @Test
    fun `control characters are removed`() =
        assertEquals(listOf("[2Jevil"), written { it.write("\u001b[2J\u0007evil\r\n") })

    @Test
    fun `a stalled output loses the oldest lines only`() {
        val lines = written { log -> (1..1500).forEach { log.write("line$it") } }
        assertEquals(1024, lines.size)
        assertEquals("line477", lines.first())
        assertEquals("line1500", lines.last())
    }
}
