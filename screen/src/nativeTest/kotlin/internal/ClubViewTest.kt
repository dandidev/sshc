package io.github.dandidev.sshc.screen.internal

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.NickRefusal
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.screen.HelpEntry
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.screen.nick
import io.github.dandidev.sshc.terminal.TextSpan
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.TextColor
import kotlin.test.Test
import kotlin.test.assertEquals

/** The words and colors a person sees for each club event, notice and prompt. */
class ClubViewTest {
    private val alice = Profile(nick("alice"), NickColor.RED)
    private val name = TextSpan("alice", TextColor.RED)
    private val fingerprint = Fingerprint("SHA256:atfHV/yeRd+dZg", short = "atfHV/ye")

    @Test
    fun `shows every event`() {
        assertEquals(StyledText(TextSpan("Welcome, "), name, TextSpan("! Type /help for commands.")), ClubView.show(ClubEvent.Welcome(alice)))
        assertEquals(StyledText(TextSpan("* "), name, TextSpan(" (atfHV/ye) joined")), ClubView.show(ClubEvent.Joined(alice, fingerprint)))
        assertEquals(StyledText(TextSpan("* "), name, TextSpan(" (atfHV/ye) left")), ClubView.show(ClubEvent.Left(alice, fingerprint)))
        assertEquals(StyledText(name, TextSpan(": hi")), ClubView.show(ClubEvent.Said(alice, "hi")))
        assertEquals(StyledText(TextSpan("* old (atfHV/ye) is now "), name), ClubView.show(ClubEvent.NickChanged(nick("old"), fingerprint, alice)))
        assertEquals(StyledText(TextSpan("* old (atfHV/ye) is now "), name), ClubView.show(ClubEvent.Renamed(nick("old"), fingerprint, alice)))
    }

    @Test
    fun `shows every notice`() {
        fun text(notice: LocalNotice) = ClubView.show(notice).map { it.plain }
        assertEquals(listOf("* /quit leave"), text(LocalNotice.Help(listOf(HelpEntry("/quit", "leave")))))
        assertEquals(listOf("* usage: /nick <name>"), text(LocalNotice.Usage("/nick <name>")))
        assertEquals(listOf("* unknown command /foo, try /help"), text(LocalNotice.UnknownCommand("/foo")))
        assertEquals(listOf("* unknown color — try: red, blue"), text(LocalNotice.UnknownColor(listOf("red", "blue"))))
        assertEquals(listOf(TOO_MANY_MESSAGES_NOTICE), text(LocalNotice.TooManyMessages))
        assertEquals(listOf(FLOODING_NOTICE), text(LocalNotice.Flooding))
        assertEquals(listOf(INPUT_OVERFLOW_NOTICE), text(LocalNotice.InputOverflow))
        assertEquals(listOf(SHUTDOWN_NOTICE), text(LocalNotice.ShuttingDown))
        assertEquals(listOf("* press Enter to send your terminal size"), text(LocalNotice.PressEnterForWidth))
        assertEquals(listOf("* width set to 60"), text(LocalNotice.WidthSet(60)))
        assertEquals(listOf("* your terminal didn't send its size, try /width <columns>"), text(LocalNotice.WidthNotSent))
        assertEquals(listOf("* rlwrap on"), text(LocalNotice.RlwrapOn))
        assertEquals(listOf("* rlwrap off"), text(LocalNotice.RlwrapOff))
        // The limits told are the ones the nick rule enforces.
        val rule = "only visible characters, at most ${Nick.MAX_LENGTH}, no space at either end and no * at the start"
        assertEquals(listOf("* this name is not allowed ($rule), please connect with another one"), text(LocalNotice.NickNotAllowed))
        assertEquals(listOf("* this name is not allowed ($rule)"), text(LocalNotice.NickChangeNotAllowed))
    }

    @Test
    fun `shows the answers to a join and to a wish`() {
        fun text(event: ClubEvent) = ClubView.show(event)?.plain
        assertEquals("* name 'alice' is taken, please connect with another one", text(ClubEvent.JoinRefused(JoinRefusal.NickTaken(nick("alice")))))
        assertEquals(ALREADY_LOGGED_IN_NOTICE, text(ClubEvent.JoinRefused(JoinRefusal.AlreadyIn)))
        assertEquals("* name 'bob' is taken", text(ClubEvent.NickRefused(nick("alice"), nick("bob"), NickRefusal.Taken)))
        assertEquals("* you are already alice", text(ClubEvent.NickRefused(nick("alice"), nick("alice"), NickRefusal.Unchanged)))
        assertEquals("* color set to red", text(ClubEvent.ColorChanged(Profile(nick("alice"), NickColor.RED))))
    }

    @Test
    fun `help is shown in two aligned columns`() {
        // The longest comes last, so that every entry has to count for the width.
        val entries = listOf(HelpEntry("/quit", "leave"), HelpEntry("/nick <name>", "change your name"))
        assertEquals(
            listOf("* /quit        leave", "* /nick <name> change your name"),
            ClubView.show(LocalNotice.Help(entries)).map { it.plain },
        )
    }

    @Test
    fun `the prompt is the colored nick and a colon`() {
        assertEquals(StyledText(name, TextSpan(": ")), ClubView.prompt(alice))
    }

    @Test
    fun `every nick color has a color of its own on the terminal`() {
        val colors = NickColor.entries.map { ClubView.prompt(Profile(nick("x"), it)).spans.first().color }
        assertEquals(colors.size, colors.toSet().size)
    }
}
