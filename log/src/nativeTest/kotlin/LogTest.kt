package io.github.dandidev.sshc.log

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant

/** The line of each level, and its columns. */
class LogTest {
    private enum class TestEvent { LEAVE }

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

    @Test
    fun `a line is the time the level the address the fingerprint the nick the event and the message`() =
        assertEquals(
            "INFO 203.0.113.7:50001 SHA256:abc 'bob' leave quit",
            logged {
                Log.info(TestEvent.LEAVE, "quit", address = "203.0.113.7:50001", fingerprint = "SHA256:abc", nick = "bob")
            },
        )

    @Test
    fun `a column nobody gave is a dash`() =
        assertEquals("INFO - - - leave quit", logged { Log.info(TestEvent.LEAVE, "quit") })

    @Test
    fun `an error has the same columns`() =
        assertEquals(
            "ERROR 203.0.113.7:50001 - - leave x",
            logged { Log.error(TestEvent.LEAVE, "x", address = "203.0.113.7:50001") },
        )

    @Test
    fun `an exception follows its error line as it is over as many lines as it has`() {
        val cause = IllegalStateException("first\nsecond", IllegalArgumentException("root"))
        assertEquals(
            "ERROR 203.0.113.7:50001 - - leave died\n" + cause.stackTraceToString().trimEnd(),
            logged { Log.error(TestEvent.LEAVE, "died", address = "203.0.113.7:50001", cause = cause) },
        )
    }

    @Test
    fun `a nick is quoted so that it cannot pass for the columns after it`() =
        assertEquals(
            "INFO - - 'x\\x27 join' leave quit",
            logged { Log.info(TestEvent.LEAVE, "quit", nick = "x' join") },
        )

    @Test
    fun `no column can start another line or act on a terminal`() =
        assertEquals(
            "INFO ab cd 'e\\x0af' leave gh",
            logged { Log.info(TestEvent.LEAVE, "g\nh", address = "a\nb", fingerprint = "c\u001bd", nick = "e\nf") },
        )
}
