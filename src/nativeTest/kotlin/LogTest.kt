package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

private const val TIME = "2026-11-24T10:00:00Z"
private const val KEY = "SHA256:abc"

// The time, the event, the connection, the ip, the fingerprint, the name asked, the nick, the result and the detail.
private const val COLUMNS = 9
private const val IP = "203.0.113.7"

/** The line of each entry, exactly, and what happens when nobody reads the log. */
class LogTest {
    private fun written(feed: (Log) -> Unit): List<String> {
        val lines = mutableListOf<String>()
        val log = Log(output = { lines += it }, now = { Instant.parse(TIME) })
        feed(log)
        log.close()
        runBlocking { log.drain() }
        return lines
    }

    private fun line(entry: LogEntry): String = written { it.write(entry) }.single()

    @Test
    fun `a person who came in is logged with the name they asked for and the nick they got`() =
        assertEquals(
            "$TIME;CONNECT;1;$IP;$KEY;alice;alice;ADMITTED;",
            line(LogEntry.Connected(1, "alice", KEY, IP, Admission.Admitted("alice"))),
        )

    @Test
    fun `a name that is no name is logged as refused without a nick`() =
        assertEquals(
            "$TIME;CONNECT;2;$IP;$KEY;evil;;NAME_NOT_ALLOWED;",
            line(LogEntry.Connected(2, "evil", KEY, IP, Admission.NameNotAllowed)),
        )

    @Test
    fun `a key that is in already is logged as refused without a nick`() =
        assertEquals(
            "$TIME;CONNECT;3;$IP;$KEY;alice;;ALREADY_IN;",
            line(LogEntry.Connected(3, "alice", KEY, IP, Admission.AlreadyIn)),
        )

    @Test
    fun `a nick that is taken is logged as refused with the nick`() =
        assertEquals(
            "$TIME;CONNECT;4;$IP;$KEY;* bob ;bob;NICK_TAKEN;",
            line(LogEntry.Connected(4, "* bob ", KEY, IP, Admission.NickTaken("bob"))),
        )

    @Test
    fun `a quit is logged by the number of the connection and nothing else of the person`() =
        assertEquals("$TIME;LEAVE;1;;;;;QUIT;", line(LogEntry.Left(1, LeaveReason.Quit)))

    @Test
    fun `a drop is logged with its reason`() =
        assertEquals("$TIME;LEAVE;1;;;;;DROPPED;FLOODING", line(LogEntry.Left(1, LeaveReason.Dropped(DropReason.FLOODING))))

    @Test
    fun `a lost connection is logged with libssh's explanation`() =
        assertEquals(
            "$TIME;LEAVE;1;;;;;LOST;Socket error: disconnected",
            line(LogEntry.Left(1, LeaveReason.Lost("Socket error: disconnected"))),
        )

    @Test
    fun `a lost connection that libssh did not explain is logged as such`() =
        assertEquals("$TIME;LEAVE;1;;;;;LOST;no error", line(LogEntry.Left(1, LeaveReason.Lost(null))))

    @Test
    fun `a login that was dropped is logged with its reason and the address and no connection`() =
        assertEquals("$TIME;DROP;;$IP;;;;LOGIN_TIMEOUT;", line(LogEntry.LoginDropped(IP, DropReason.LOGIN_TIMEOUT)))

    @Test
    fun `a note is its text in the last column`() = assertEquals("$TIME;NOTE;;;;;;;Server stopped.", line(LogEntry.Note("Server stopped.")))

    @Test
    fun `every kind of line has the same columns`() {
        val entries = listOf(
            LogEntry.Connected(1, "alice", KEY, IP, Admission.Admitted("alice")),
            LogEntry.Connected(2, "alice", KEY, IP, Admission.AlreadyIn),
            LogEntry.Left(1, LeaveReason.Quit),
            LogEntry.Left(1, LeaveReason.Lost("x")),
            LogEntry.LoginDropped(IP, DropReason.LOGIN_TIMEOUT),
            LogEntry.Note("text"),
        )
        assertEquals(setOf(COLUMNS), written { log -> entries.forEach(log::write) }.map { it.split(";").size }.toSet())
    }

    @Test
    fun `nothing a client sent can add a column`() {
        val line = line(LogEntry.Connected(1, "a;b;c", KEY, IP, Admission.Admitted("a;b;c")))
        assertEquals(COLUMNS, line.split(";").size, line)
        assertEquals("a_b_c", line.split(";")[5])
    }

    @Test
    fun `control characters are removed`() =
        assertEquals("$TIME;NOTE;;;;;;;[2Jevil", line(LogEntry.Note("\u001b[2J\u0007evil\r\n")))

    @Test
    fun `lines arrive in order`() {
        val lines = written {
            it.write(LogEntry.Note("first"))
            it.write(LogEntry.Note("second"))
        }
        assertEquals(listOf("first", "second"), lines.map { it.substringAfterLast(";") })
    }

    @Test
    fun `a stalled output loses the oldest lines only`() {
        val lines = written { log -> (1..1500).forEach { log.write(LogEntry.Note("line$it")) } }
        assertEquals(1024, lines.size)
        assertEquals("line477", lines.first().substringAfterLast(";"))
        assertEquals("line1500", lines.last().substringAfterLast(";"))
    }
}
