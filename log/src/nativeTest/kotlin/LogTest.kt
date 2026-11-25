package io.github.dandidev.sshc.log

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant

/** The line of each level. */
class LogTest {
    // The log is the process's own, so what an earlier test left in it goes first.
    @BeforeTest
    fun emptyTheLog() {
        LogOutput.takeQueued()
    }

    // The one line [log] queued, without its time, which has to be the time of the call.
    private fun logged(log: () -> Unit): String {
        val before = Clock.System.now()
        log()
        val line = LogOutput.takeQueued().single()
        val time = Instant.parse(line.substringBefore(' '))
        assertEquals(true, time in before..Clock.System.now(), line)
        return line.substringAfter(' ')
    }

    @Test
    fun `a line is the time the level and the text`() =
        assertEquals("INFO Server stopped.", logged { Log.info("Server stopped.") })

    @Test
    fun `an error is logged with its level`() =
        assertEquals("ERROR Accept error: x", logged { Log.error("Accept error: x") })

    @Test
    fun `a text cannot start another line or act on a terminal`() =
        assertEquals("INFO a[2Jbc", logged { Log.info("a\u001b[2J\u0007b\r\nc") })
}
