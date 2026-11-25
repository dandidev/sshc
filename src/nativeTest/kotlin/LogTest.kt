package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.ssh.AuthResult
import io.github.dandidev.sshc.ssh.LoginEnd
import io.github.dandidev.sshc.ssh.RefusedRequest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

private const val TIME = "2026-11-24T10:00:00Z"
private const val KEY = "SHA256:abc"

// The time, the event, the connection, the address, the fingerprint, the name asked, the nick, the result and the detail.
private const val COLUMNS = 9
private const val ADDRESS = "203.0.113.7:50001"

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

    private fun line(entry: LogEntry): String = written { it.queue(entry) }.single()

    @Test
    fun `a person who came in is logged with the name they asked for and the nick they got`() =
        assertEquals(
            "$TIME;CONNECT;1;$ADDRESS;$KEY;alice;alice;ADMITTED;",
            line(LogEntry.Connected(1, "alice", KEY, ADDRESS, Admission.Admitted("alice"))),
        )

    @Test
    fun `a name that is no name is logged as refused without a nick`() =
        assertEquals(
            "$TIME;CONNECT;2;$ADDRESS;$KEY;evil;;NICK_NOT_ALLOWED;",
            line(LogEntry.Connected(2, "evil", KEY, ADDRESS, Admission.NickNotAllowed)),
        )

    @Test
    fun `a key that is in already is logged as refused without a nick`() =
        assertEquals(
            "$TIME;CONNECT;3;$ADDRESS;$KEY;alice;;ALREADY_IN;",
            line(LogEntry.Connected(3, "alice", KEY, ADDRESS, Admission.AlreadyIn)),
        )

    @Test
    fun `a nick that is taken is logged as refused with the nick`() =
        assertEquals(
            "$TIME;CONNECT;4;$ADDRESS;$KEY;* bob ;bob;NICK_TAKEN;",
            line(LogEntry.Connected(4, "* bob ", KEY, ADDRESS, Admission.NickTaken("bob"))),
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
        assertEquals("$TIME;DROP;;$ADDRESS;;;;LOGIN_TIMEOUT;", line(LogEntry.LoginDropped(ADDRESS, DropReason.LOGIN_TIMEOUT)))

    @Test
    fun `a password attempt is logged with the address and the user name`() =
        assertEquals(
            "$TIME;AUTH;;$ADDRESS;;root;;PASSWORD_REFUSED;",
            line(LogEntry.Auth(ADDRESS, "root", null, AuthResult.PASSWORD_REFUSED)),
        )

    @Test
    fun `an accepted key is logged with its fingerprint`() =
        assertEquals(
            "$TIME;AUTH;;$ADDRESS;$KEY;alice;;KEY_ACCEPTED;",
            line(LogEntry.Auth(ADDRESS, "alice", KEY, AuthResult.KEY_ACCEPTED)),
        )

    @Test
    fun `a refused exec and another refused request are logged as such`() =
        assertEquals(
            listOf("$TIME;REQUEST;;$ADDRESS;$KEY;alice;;EXEC_REFUSED;", "$TIME;REQUEST;;$ADDRESS;$KEY;alice;;REQUEST_REFUSED;"),
            written { log ->
                log.queue(LogEntry.RequestRefused(ADDRESS, "alice", KEY, RefusedRequest.EXEC))
                log.queue(LogEntry.RequestRefused(ADDRESS, "alice", KEY, RefusedRequest.OTHER))
            },
        )

    @Test
    fun `a failed login is logged with where it ended and libssh's explanation`() =
        assertEquals(
            "$TIME;LOGIN_FAILED;;$ADDRESS;;;;KEX_FAILED;no common algorithm",
            line(LogEntry.LoginFailed(ADDRESS, LoginEnd.KEX_FAILED, "no common algorithm")),
        )

    @Test
    fun `a failed login without an explanation has an empty detail`() =
        assertEquals("$TIME;LOGIN_FAILED;;$ADDRESS;;;;CLOSED_BEFORE_SSH;", line(LogEntry.LoginFailed(ADDRESS, LoginEnd.CLOSED_BEFORE_SSH, null)))

    @Test
    fun `a nick change is logged by the connection with the new nick and the old one`() =
        assertEquals("$TIME;NICK_CHANGE;1;;;;carol;CHANGED;alice", line(LogEntry.NickChange(1, "alice", "carol", NickChangeResult.CHANGED)))

    @Test
    fun `a taken nick is logged with the nick that was asked for`() =
        assertEquals("$TIME;NICK_CHANGE;1;;;;bob;NICK_TAKEN;alice", line(LogEntry.NickChange(1, "alice", "bob", NickChangeResult.NICK_TAKEN)))

    @Test
    fun `a note is its text in the last column`() = assertEquals("$TIME;NOTE;;;;;;;Server stopped.", line(LogEntry.Note("Server stopped.")))

    @Test
    fun `every kind of line has the same columns`() {
        val entries = listOf(
            LogEntry.Connected(1, "alice", KEY, ADDRESS, Admission.Admitted("alice")),
            LogEntry.Connected(2, "alice", KEY, ADDRESS, Admission.AlreadyIn),
            LogEntry.Left(1, LeaveReason.Quit),
            LogEntry.Left(1, LeaveReason.Lost("x")),
            LogEntry.LoginDropped(ADDRESS, DropReason.LOGIN_TIMEOUT),
            LogEntry.Auth(ADDRESS, "root", null, AuthResult.PASSWORD_REFUSED),
            LogEntry.RequestRefused(ADDRESS, "alice", KEY, RefusedRequest.EXEC),
            LogEntry.LoginFailed(ADDRESS, LoginEnd.KEX_FAILED, "x"),
            LogEntry.NickChange(1, "alice", "carol", NickChangeResult.CHANGED),
            LogEntry.Note("text"),
        )
        assertEquals(setOf(COLUMNS), written { log -> entries.forEach(log::queue) }.map { it.split(";").size }.toSet())
    }

    @Test
    fun `nothing a client sent can add a column`() {
        val line = line(LogEntry.Connected(1, "a;b;c", KEY, ADDRESS, Admission.Admitted("a;b;c")))
        assertEquals(COLUMNS, line.split(";").size, line)
        assertEquals("a_b_c", line.split(";")[5])
    }

    @Test
    fun `control characters are removed`() =
        assertEquals("$TIME;NOTE;;;;;;;[2Jevil", line(LogEntry.Note("\u001b[2J\u0007evil\r\n")))

    @Test
    fun `lines arrive in order`() {
        val lines = written {
            it.queue(LogEntry.Note("first"))
            it.queue(LogEntry.Note("second"))
        }
        assertEquals(listOf("first", "second"), lines.map { it.substringAfterLast(";") })
    }

    @Test
    fun `a stalled output loses the oldest lines only`() {
        val lines = written { log -> (1..1500).forEach { log.queue(LogEntry.Note("line$it")) } }
        assertEquals(1024, lines.size)
        assertEquals("line477", lines.first().substringAfterLast(";"))
        assertEquals("line1500", lines.last().substringAfterLast(";"))
    }
}
