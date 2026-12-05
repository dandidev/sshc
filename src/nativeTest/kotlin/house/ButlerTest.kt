package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.RecordingClub
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.command.HELP_ENTRIES
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.presence
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog
import io.github.dandidev.sshc.screen.Screen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

private val PRESENCE = presence("butler")

// So wide that no reply is wrapped.
private const val WIDTH = 10_000

/** What a person's typed line does to the club and the screen. */
class ButlerTest {
    private val club = RecordingClub()
    private val written = StringBuilder()
    private val screen = Screen(output = { written.append(it) }).also {
        it.trySetWidth(WIDTH)
        written.clear()
    }
    private val badge = Badge(PRESENCE, fingerprint("butler"), Profile(nick("alice"), NickColor.RED))
    private val ssh = FakeSshServer()
    private val client = ssh.client("butler")

    // So many lines are allowed that no test meets the message limit.
    private val butler = Butler(
        client.id, VisitLog("203.0.113.7:50001", fingerprint("butler")), ssh, badge, screen, club.mailroom,
        FloodGuard(clock = { Duration.ZERO }, burst = 100), pickColor = { NickColor.GREEN },
        waitingLines = WaitingLines { Duration.ZERO },
    )

    private fun type(line: String) {
        assertNull(butler.handleLine(line), "'$line' ended the visit")
    }

    // What the person is shown as replies since the last call.
    private fun takeScreen(): String = written.toString().also { written.clear() }

    // The replies [lines] as the person gets them, each ended.
    private fun shown(vararg lines: String): String = lines.joinToString("") { "$it\r\n" }

    @Test
    fun `a message is given to the club and shows nothing`() {
        type("hello")
        assertEquals(listOf<ClubCommand>(ClubCommand.Say(PRESENCE, "hello")), club.applied)
        assertEquals("", takeScreen())
    }

    @Test
    fun `nick and color are given to the club`() {
        type("/nick ali")
        type("/color random")
        val expected = listOf<ClubCommand>(
            ClubCommand.ChangeNick(PRESENCE, nick("ali")),
            ClubCommand.ChangeColor(PRESENCE, NickColor.GREEN),
        )
        assertEquals(expected, club.applied)
    }

    @Test
    fun `a name that is no nick is told with the rule and logged and gives the club nothing`() {
        takeLogged()
        type("/nick *x")
        val notAllowed = "* this name is not allowed (only visible characters, at most 24, no space at either end " +
            "and no * at the start)"
        assertEquals(shown(notAllowed), takeScreen())
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:butler 'alice' nick not changed to '*x': nick not allowed"), takeLogged())
        assertTrue(club.applied.isEmpty())
    }

    @Test
    fun `the club's answer is brought back under the line and a nick change is logged`() {
        club.apply(ClubCommand.Join(PRESENCE, fingerprint("butler"), nick("alice"), NickColor.RED))
        club.takeEvents(PRESENCE)
        takeLogged()
        type("/nick carol")
        assertTrue("is now" in takeScreen())
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:butler 'alice' nick changed to 'carol'"), takeLogged())
        type("/color blue")
        assertEquals(shown("* color set to blue"), takeScreen())
    }

    @Test
    fun `the club's answer is written on the badge`() {
        club.apply(ClubCommand.Join(PRESENCE, fingerprint("butler"), nick("alice"), NickColor.RED))
        club.takeEvents(PRESENCE)
        type("/nick carol")
        assertEquals("carol", badge.profile.nick.toString())
    }

    @Test
    fun `news is brought from the pigeonhole onto the badge and the screen`() {
        club.apply(ClubCommand.Join(PRESENCE, fingerprint("butler"), nick("alice"), NickColor.BLUE))
        butler.bringNews()
        assertEquals(NickColor.BLUE, badge.profile.color)
        assertTrue("Welcome, " in takeScreen())
    }

    @Test
    fun `a color is found by its name in any letter case`() {
        type("/color Blue")
        type("/color PINK")
        val expected = listOf<ClubCommand>(
            ClubCommand.ChangeColor(PRESENCE, NickColor.BLUE),
            ClubCommand.ChangeColor(PRESENCE, NickColor.PINK),
        )
        assertEquals(expected, club.applied)
    }

    @Test
    fun `random is the color that was picked`() {
        type("/color RANDOM")
        assertEquals(listOf<ClubCommand>(ClubCommand.ChangeColor(PRESENCE, NickColor.GREEN)), club.applied)
    }

    @Test
    fun `a word that is no color gets the list of colors and gives the club nothing`() {
        type("/color purple")
        assertEquals(shown("* unknown color — try: red, green, yellow, blue, magenta, cyan, orange, pink"), takeScreen())
        assertTrue(club.applied.isEmpty())
    }

    @Test
    fun `quit is the person's last line and gives the club nothing`() {
        assertEquals(LeaveReason.Quit, butler.handleLine("/quit"))
        assertTrue(club.applied.isEmpty())
    }

    @Test
    fun `help writes the help`() {
        type("/help")
        val help = takeScreen()
        for (entry in HELP_ENTRIES) assertTrue(entry.help in help, help)
    }

    @Test
    fun `a misused and an unknown command are answered and give the club nothing`() {
        type("/nick")
        type("/foo secret")
        assertEquals(shown("* usage: /nick <name>", "* unknown command /foo, try /help"), takeScreen())
        assertTrue(club.applied.isEmpty())
    }

    @Test
    fun `width sets it and asks alone and shows the usage for anything else`() {
        type("/width 60")
        type("/width")
        assertEquals(shown("* width set to 60", "* press Enter to send your terminal size"), takeScreen())
        screen.trySetWidth(WIDTH)
        takeScreen()
        for (argument in listOf("0", "10001", "-5", "abc", "12x", "99999999999999999999")) type("/width $argument")
        assertEquals(shown("* usage: /width [columns]").repeat(6), takeScreen())
    }

    @Test
    fun `rlwrap takes on or off in any case and shows the usage for anything else`() {
        type("/rlwrap ON")
        type("/rlwrap off")
        assertEquals(shown("* rlwrap on", "* rlwrap off"), takeScreen())
        type("/rlwrap maybe")
        type("/rlwrap on off")
        assertEquals(shown("* usage: /rlwrap on|off").repeat(2), takeScreen())
    }
}
