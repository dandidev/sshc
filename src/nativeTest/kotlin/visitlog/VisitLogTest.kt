package io.github.dandidev.sshc.visitlog

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickRules
import io.github.dandidev.sshc.chat.Renaming
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.username
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

private const val WHO = "INFO 203.0.113.7:50001 SHA256:alice"
private val RULES = NickRules(maxLength = 24, reservedFirst = '*')

/** The words the log gets about one person's visit. */
class VisitLogTest {
    private val log = VisitLog("203.0.113.7:50001", Fingerprint("SHA256:alice"))

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    @Test
    fun `a person who came in is logged with their nick and key and address`() {
        log.joined(Admission.Admitted("alice"), username("alice"))
        assertEquals(listOf("$WHO 'alice' join accepted"), takeLogged())
    }

    @Test
    fun `each refusal is logged with the user name and why`() {
        log.joined(Admission.NickNotAllowed(RULES), username("ali\u0007ce"))
        log.joined(Admission.AlreadyIn, username("alice"))
        log.joined(Admission.NickTaken("ALICE"), username("ALICE"))
        val expected = listOf(
            "$WHO - join refused, username 'ali\\x07ce': nick not allowed",
            "$WHO - join refused, username 'alice': already in",
            "$WHO - join refused, username 'ALICE': nick taken",
        )
        assertEquals(expected, takeLogged())
    }

    @Test
    fun `each answer to a wish for another nick is logged with the old nick`() {
        log.renamed("carol", Renaming.Renamed("alice", "carol"))
        log.renamed("bob", Renaming.NickTaken("alice"))
        log.renamed("*x", Renaming.NickNotAllowed("alice", RULES))
        log.renamed("alice", Renaming.Unchanged("alice"))
        val expected = listOf(
            "$WHO 'alice' nick changed to 'carol'",
            "$WHO 'alice' nick not changed to 'bob': nick taken",
            "$WHO 'alice' nick not changed to '*x': nick not allowed",
            "$WHO 'alice' nick not changed to 'alice': unchanged",
        )
        assertEquals(expected, takeLogged())
    }

    @Test
    fun `a quit and a drop and a shutdown are logged as what they are`() {
        log.left(LeaveReason.Quit, "alice")
        log.left(LeaveReason.Dropped(DropReason.NOT_READING), "alice")
        log.left(LeaveReason.Shutdown, "alice")
        val expected = listOf(
            "$WHO 'alice' leave quit",
            "$WHO 'alice' leave dropped, not reading",
            "$WHO 'alice' leave server shutdown",
        )
        assertEquals(expected, takeLogged())
    }

    @Test
    fun `a lost connection is logged with libssh's explanation or as without one`() {
        log.left(LeaveReason.Lost("Socket error: disconnected"), "alice")
        log.left(LeaveReason.Lost(null), "alice")
        val expected = listOf(
            "$WHO 'alice' leave connection lost ('Socket error: disconnected')",
            "$WHO 'alice' leave connection lost (no error)",
        )
        assertEquals(expected, takeLogged())
    }

    @Test
    fun `an explanation with a quote or a line end or a control character stays in its quotes`() {
        log.left(LeaveReason.Lost("bad'\u001b[2J\nmore"), "alice")
        assertEquals(listOf("$WHO 'alice' leave connection lost ('bad\\x27\\x1b[2J\\x0amore')"), takeLogged())
    }

    @Test
    fun `a nick cannot end its quotes in the leave line`() {
        log.left(LeaveReason.Shutdown, "x': quit")
        assertEquals(listOf("$WHO 'x\\x27: quit' leave server shutdown"), takeLogged())
    }
}
