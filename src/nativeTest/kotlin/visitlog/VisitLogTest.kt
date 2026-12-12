package io.github.dandidev.sshc.visitlog

import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.NickRefusal
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.text.Text
import io.github.dandidev.sshc.username
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

private const val WHO = "INFO 203.0.113.7:50001 SHA256:alice"

/** The words the log gets about one person's visit. */
class VisitLogTest {
    private val log = VisitLog("203.0.113.7:50001", fingerprint("alice"))

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    @Test
    fun `a person who came in is logged with their nick and key and address`() {
        log.welcomed(ClubEvent.Welcome(Profile(nick("alice"), NickColor.RED)))
        assertEquals(listOf("$WHO 'alice' join accepted"), takeLogged())
    }

    @Test
    fun `each refusal is logged with the user name and why`() {
        log.refusedName(username("ali\u0007ce"))
        log.refused(JoinRefusal.AlreadyIn, username("alice"))
        log.refused(JoinRefusal.NickTaken(nick("ALICE")), username("ALICE"))
        val expected = listOf(
            "$WHO - join refused, username 'ali\\x07ce': nick not allowed",
            "$WHO - join refused, username 'alice': already in",
            "$WHO - join refused, username 'ALICE': nick taken",
        )
        assertEquals(expected, takeLogged())
    }

    @Test
    fun `a join that was never answered is logged with the user name and why`() {
        log.joinTimedOut(username("alice"))
        log.joinAbandoned(username("alice"), "connection lost")
        val expected = listOf(
            "$WHO - join refused, username 'alice': no answer from the club",
            "$WHO - join abandoned, username 'alice': connection lost",
        )
        assertEquals(expected, takeLogged())
    }

    @Test
    fun `each answer to a wish for another nick is logged with the old nick`() {
        log.answered(ClubEvent.Renamed(nick("alice"), fingerprint("alice"), Profile(nick("carol"), NickColor.RED)))
        log.answered(ClubEvent.NickRefused(nick("alice"), nick("bob"), NickRefusal.Taken))
        log.renameNotAllowed(nick("alice"), Text.of("*x"))
        log.answered(ClubEvent.NickRefused(nick("alice"), nick("alice"), NickRefusal.Unchanged))
        val expected = listOf(
            "$WHO 'alice' nick changed to 'carol'",
            "$WHO 'alice' nick not changed to 'bob': nick taken",
            "$WHO 'alice' nick not changed to '*x': nick not allowed",
            "$WHO 'alice' nick not changed to 'alice': unchanged",
        )
        assertEquals(expected, takeLogged())
    }

    @Test
    fun `the answers that are for the screen only are not logged`() {
        log.answered(ClubEvent.ColorChanged(Profile(nick("alice"), NickColor.RED)))
        log.answered(ClubEvent.MessageSaid)
        log.answered(ClubEvent.Welcome(Profile(nick("alice"), NickColor.RED)))
        log.answered(ClubEvent.JoinRefused(JoinRefusal.AlreadyIn))
        assertEquals(emptyList(), takeLogged())
    }

    @Test
    fun `a quit and a drop and a shutdown are logged as what they are`() {
        log.left(LeaveReason.Quit, nick("alice"))
        log.left(LeaveReason.Dropped(DropReason.NOT_READING), nick("alice"))
        log.left(LeaveReason.Shutdown, nick("alice"))
        val expected = listOf(
            "$WHO 'alice' leave quit",
            "$WHO 'alice' leave dropped, not reading",
            "$WHO 'alice' leave server shutdown",
        )
        assertEquals(expected, takeLogged())
    }

    @Test
    fun `a lost connection is logged with libssh's explanation or as without one`() {
        log.left(LeaveReason.Lost("Socket error: disconnected"), nick("alice"))
        log.left(LeaveReason.Lost(null), nick("alice"))
        val expected = listOf(
            "$WHO 'alice' leave connection lost ('Socket error: disconnected')",
            "$WHO 'alice' leave connection lost (no error)",
        )
        assertEquals(expected, takeLogged())
    }

    @Test
    fun `an explanation with a quote or a line end or a control character stays in its quotes`() {
        log.left(LeaveReason.Lost("bad'\u001b[2J\nmore"), nick("alice"))
        assertEquals(listOf("$WHO 'alice' leave connection lost ('bad\\x27\\x1b[2J\\x0amore')"), takeLogged())
    }

    @Test
    fun `a nick cannot end its quotes in the leave line`() {
        log.left(LeaveReason.Shutdown, nick("x': quit"))
        assertEquals(listOf("$WHO 'x\\x27: quit' leave server shutdown"), takeLogged())
    }
}
