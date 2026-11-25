package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.ssh.AuthResult
import io.github.dandidev.sshc.ssh.LoginEnd
import io.github.dandidev.sshc.ssh.RawUsername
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
            "$TIME\tCONNECT\t1\t$ADDRESS\t$KEY\talice\talice\tADMITTED\t",
            line(LogEntry.Connected(1, username("alice"), KEY, ADDRESS, Admission.Admitted("alice"))),
        )

    @Test
    fun `a name that is no name is logged as refused without a nick`() =
        assertEquals(
            "$TIME\tCONNECT\t2\t$ADDRESS\t$KEY\tevil\t\tNICK_NOT_ALLOWED\t",
            line(LogEntry.Connected(2, username("evil"), KEY, ADDRESS, Admission.NickNotAllowed)),
        )

    @Test
    fun `a key that is in already is logged as refused without a nick`() =
        assertEquals(
            "$TIME\tCONNECT\t3\t$ADDRESS\t$KEY\talice\t\tALREADY_IN\t",
            line(LogEntry.Connected(3, username("alice"), KEY, ADDRESS, Admission.AlreadyIn)),
        )

    @Test
    fun `a nick that is taken is logged as refused with the nick`() =
        assertEquals(
            "$TIME\tCONNECT\t4\t$ADDRESS\t$KEY\t* bob \tbob\tNICK_TAKEN\t",
            line(LogEntry.Connected(4, username("* bob "), KEY, ADDRESS, Admission.NickTaken("bob"))),
        )

    @Test
    fun `a quit is logged by the number of the connection and nothing else of the person`() =
        assertEquals("$TIME\tLEAVE\t1\t\t\t\t\tQUIT\t", line(LogEntry.Left(1, LeaveReason.Quit)))

    @Test
    fun `a visit the shutdown ended is logged as such`() =
        assertEquals("$TIME\tLEAVE\t1\t\t\t\t\tSHUTDOWN\t", line(LogEntry.Left(1, LeaveReason.Shutdown)))

    @Test
    fun `a drop is logged with its reason`() =
        assertEquals("$TIME\tLEAVE\t1\t\t\t\t\tDROPPED\tFLOODING", line(LogEntry.Left(1, LeaveReason.Dropped(DropReason.FLOODING))))

    @Test
    fun `a lost connection is logged with libssh's explanation`() =
        assertEquals(
            "$TIME\tLEAVE\t1\t\t\t\t\tLOST\tSocket error: disconnected",
            line(LogEntry.Left(1, LeaveReason.Lost("Socket error: disconnected"))),
        )

    @Test
    fun `a lost connection that libssh did not explain is logged as such`() =
        assertEquals("$TIME\tLEAVE\t1\t\t\t\t\tLOST\tno error", line(LogEntry.Left(1, LeaveReason.Lost(null))))

    @Test
    fun `a login that was dropped is logged with its reason and the address and no connection`() =
        assertEquals("$TIME\tDROP\t\t$ADDRESS\t\t\t\tLOGIN_TIMEOUT\t", line(LogEntry.LoginDropped(ADDRESS, DropReason.LOGIN_TIMEOUT)))

    @Test
    fun `a password attempt is logged with the address and the user name`() =
        assertEquals(
            "$TIME\tAUTH\t\t$ADDRESS\t\troot\t\tPASSWORD_REFUSED\t",
            line(LogEntry.Auth(ADDRESS, username("root"), null, AuthResult.PASSWORD_REFUSED)),
        )

    @Test
    fun `an accepted key is logged with its fingerprint`() =
        assertEquals(
            "$TIME\tAUTH\t\t$ADDRESS\t$KEY\talice\t\tKEY_ACCEPTED\t",
            line(LogEntry.Auth(ADDRESS, username("alice"), KEY, AuthResult.KEY_ACCEPTED)),
        )

    @Test
    fun `a refused exec and another refused request are logged as such`() =
        assertEquals(
            listOf("$TIME\tREQUEST\t\t$ADDRESS\t$KEY\talice\t\tEXEC_REFUSED\t", "$TIME\tREQUEST\t\t$ADDRESS\t$KEY\talice\t\tREQUEST_REFUSED\t"),
            written { log ->
                log.queue(LogEntry.RequestRefused(ADDRESS, username("alice"), KEY, RefusedRequest.EXEC))
                log.queue(LogEntry.RequestRefused(ADDRESS, username("alice"), KEY, RefusedRequest.OTHER))
            },
        )

    @Test
    fun `a failed login is logged with where it ended and libssh's explanation`() =
        assertEquals(
            "$TIME\tLOGIN_FAILED\t\t$ADDRESS\t\t\t\tKEX_FAILED\tno common algorithm",
            line(LogEntry.LoginFailed(ADDRESS, LoginEnd.KEX_FAILED, "no common algorithm")),
        )

    @Test
    fun `a failed login without an explanation has an empty detail`() =
        assertEquals("$TIME\tLOGIN_FAILED\t\t$ADDRESS\t\t\t\tCLOSED_BEFORE_SSH\t", line(LogEntry.LoginFailed(ADDRESS, LoginEnd.CLOSED_BEFORE_SSH, null)))

    @Test
    fun `a nick change is logged by the connection with the new nick and the old one`() =
        assertEquals("$TIME\tNICK_CHANGE\t1\t\t\t\tcarol\tCHANGED\talice", line(LogEntry.NickChange(1, "alice", "carol", NickChangeResult.CHANGED)))

    @Test
    fun `a taken nick is logged with the nick that was asked for`() =
        assertEquals("$TIME\tNICK_CHANGE\t1\t\t\t\tbob\tNICK_TAKEN\talice", line(LogEntry.NickChange(1, "alice", "bob", NickChangeResult.NICK_TAKEN)))

    @Test
    fun `a note is its text in the last column`() = assertEquals("$TIME\tNOTE\t\t\t\t\t\t\tServer stopped.", line(LogEntry.Note("Server stopped.")))

    @Test
    fun `every kind of line has the same columns`() {
        val entries = listOf(
            LogEntry.Connected(1, username("alice"), KEY, ADDRESS, Admission.Admitted("alice")),
            LogEntry.Connected(2, username("alice"), KEY, ADDRESS, Admission.AlreadyIn),
            LogEntry.Left(1, LeaveReason.Quit),
            LogEntry.Left(1, LeaveReason.Lost("x")),
            LogEntry.LoginDropped(ADDRESS, DropReason.LOGIN_TIMEOUT),
            LogEntry.Auth(ADDRESS, username("root"), null, AuthResult.PASSWORD_REFUSED),
            LogEntry.RequestRefused(ADDRESS, username("alice"), KEY, RefusedRequest.EXEC),
            LogEntry.LoginFailed(ADDRESS, LoginEnd.KEX_FAILED, "x"),
            LogEntry.NickChange(1, "alice", "carol", NickChangeResult.CHANGED),
            LogEntry.Note("text"),
        )
        assertEquals(setOf(COLUMNS), written { log -> entries.forEach(log::queue) }.map { it.split("\t").size }.toSet())
    }

    @Test
    fun `nothing a client sent can add a column`() {
        val line = line(LogEntry.Connected(1, username("a\tb\nc"), KEY, ADDRESS, Admission.Admitted("a\tb\nc")))
        assertEquals(COLUMNS, line.split("\t").size, line)
        assertEquals("a\\x09b\\x0ac", line.split("\t")[5], "the name, escaped")
        assertEquals("abc", line.split("\t")[6], "the nick, without what can't be shown")
    }

    // The name column of a line for a client that sent [bytes] as its user name.
    private fun nameLogged(bytes: ByteArray): String =
        line(LogEntry.Auth(ADDRESS, RawUsername(bytes), null, AuthResult.PASSWORD_REFUSED)).split("\t")[5]

    private fun nameLogged(text: String): String = nameLogged(text.encodeToByteArray())

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `signs that show stay as they are`() =
        assertEquals("a;b,c._d@e-f+g!h#i/j:k=l?m[n]o{p}q~r'\"", nameLogged("a;b,c._d@e-f+g!h#i/j:k=l?m[n]o{p}q~r'\""))

    @Test
    fun `a space stays`() = assertEquals("John Smith", nameLogged("John Smith"))

    @Test
    fun `letters of any script stay`() {
        for (name in listOf("éva", "Ölçü", "张伟", "Δημήτρης", "аlice", "שלום")) assertEquals(name, nameLogged(name))
    }

    @Test
    fun `a combining accent and an emoji stay`() {
        assertEquals("é", nameLogged("é"))
        assertEquals("👍", nameLogged("👍"))
    }

    @Test
    fun `control characters are escaped byte by byte`() {
        assertEquals("\\x00\\x07\\x08\\x09\\x0a\\x0d\\x7f", nameLogged("\u0000\u0007\b\t\n\r\u007f"))
        assertEquals("\\x1b[2Jevil", nameLogged("\u001b[2Jevil"))
    }

    @Test
    fun `C1 control characters are escaped as their two bytes`() {
        assertEquals("\\xc2\\x85", nameLogged("\u0085"))
        assertEquals("\\xc2\\x9b31m", nameLogged("\u009b31m"))
    }

    @Test
    fun `invisible characters are escaped`() {
        assertEquals("a\\xe2\\x80\\x8bb", nameLogged("a​b"), "zero-width space")
        assertEquals("a\\xc2\\xadb", nameLogged("a­b"), "soft hyphen")
        assertEquals("\\xef\\xbb\\xbfa", nameLogged("﻿a"), "byte order mark")
        assertEquals("a\\xe2\\x80\\x8e", nameLogged("a‎"), "left-to-right mark")
        assertEquals("👨\\xe2\\x80\\x8d👩", nameLogged("👨‍👩"), "zero-width joiner")
    }

    @Test
    fun `an invisible character above U+FFFF is escaped as its four bytes`() =
        assertEquals("a\\xf3\\xa0\\x81\\x81", nameLogged("a\uDB40\uDC41"), "the tag character U+E0041")

    @Test
    fun `a refused nick change is logged with the nick asked for escaped`() =
        assertEquals(
            "$TIME\tNICK_CHANGE\t1\t\t\t\tali\\xe2\\x80\\x8bce\tNICK_NOT_ALLOWED\talice",
            line(LogEntry.NickChange(1, "alice", "ali\u200Bce", NickChangeResult.NICK_NOT_ALLOWED)),
        )

    @Test
    fun `direction overrides and line separators are escaped`() {
        assertEquals("\\xe2\\x80\\xaeevil", nameLogged("‮evil"), "right-to-left override")
        assertEquals("\\xe2\\x81\\xa6a", nameLogged("⁦a"), "left-to-right isolate")
        assertEquals("a\\xe2\\x80\\xa8b", nameLogged("a b"), "line separator")
    }

    @Test
    fun `the escape character is escaped so that an escape can't be faked`() =
        assertEquals("\\x5cx07", nameLogged("\\x07"))

    @Test
    fun `bytes that are no UTF-8 are escaped one by one`() {
        assertEquals("a\\xffb", nameLogged(bytes('a'.code, 0xff, 'b'.code)), "a byte UTF-8 never uses")
        assertEquals("\\x80", nameLogged(bytes(0x80)), "a continuation byte alone")
        assertEquals("a\\xe2\\x82", nameLogged(bytes('a'.code, 0xe2, 0x82)), "a sequence cut off at the end")
        assertEquals("\\xe2\\x82a", nameLogged(bytes(0xe2, 0x82, 'a'.code)), "a sequence cut off by a letter")
    }

    @Test
    fun `forms that UTF-8 forbids are escaped`() {
        assertEquals("\\xc0\\xaf", nameLogged(bytes(0xc0, 0xaf)), "an overlong slash")
        assertEquals("\\xe0\\x80\\xaf", nameLogged(bytes(0xe0, 0x80, 0xaf)), "an overlong slash in three bytes")
        assertEquals("\\xed\\xa0\\x80", nameLogged(bytes(0xed, 0xa0, 0x80)), "a surrogate")
        assertEquals("\\xf4\\x90\\x80\\x80", nameLogged(bytes(0xf4, 0x90, 0x80, 0x80)), "above U+10FFFF")
    }

    @Test
    fun `an empty name is an empty column`() = assertEquals("", nameLogged(ByteArray(0)))

    @Test
    fun `control characters are removed`() =
        assertEquals("$TIME\tNOTE\t\t\t\t\t\t\t[2Jevil", line(LogEntry.Note("\u001b[2J\u0007evil\r\n")))

    @Test
    fun `lines arrive in order`() {
        val lines = written {
            it.queue(LogEntry.Note("first"))
            it.queue(LogEntry.Note("second"))
        }
        assertEquals(listOf("first", "second"), lines.map { it.substringAfterLast("\t") })
    }

    @Test
    fun `a stalled output loses the oldest lines only`() {
        val lines = written { log -> (1..1500).forEach { log.queue(LogEntry.Note("line$it")) } }
        assertEquals(1024, lines.size)
        assertEquals("line477", lines.first().substringAfterLast("\t"))
        assertEquals("line1500", lines.last().substringAfterLast("\t"))
    }
}
