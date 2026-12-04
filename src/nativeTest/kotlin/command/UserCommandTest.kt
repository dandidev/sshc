package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.screen.LocalNotice
import io.github.dandidev.sshc.text.Text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** How a typed line is read, and what is known of each command. */
class UserCommandTest {
    @Test
    fun `plain text is a message`() = assertEquals(ParsedLine.ForClub.Message("hello /nick"), parseLine("hello /nick"))

    @Test
    fun `a double slash sends a literal slash`() = assertEquals(ParsedLine.ForClub.Message("/etc/passwd"), parseLine("//etc/passwd"))

    @Test
    fun `unknown commands never become messages`() {
        assertEquals(ParsedLine.Local.Refused(LocalNotice.UnknownCommand("/foo")), parseLine("/foo secret"))
        assertEquals(ParsedLine.Local.Refused(LocalNotice.UnknownCommand("/quitter")), parseLine("/quitter"))
        assertEquals(ParsedLine.Local.Refused(LocalNotice.UnknownCommand("/")), parseLine("/"))
    }

    @Test
    fun `a command gets its trimmed argument`() {
        assertEquals(ParsedLine.ForClub.ChangeNick(nick("Őry Béla")), parseLine("/nick   Őry Béla "))
    }

    @Test
    fun `a command without the argument it needs is refused with its usage`() {
        assertEquals(ParsedLine.Local.Refused(LocalNotice.Usage("/nick <name>")), parseLine("/nick"))
        assertEquals(ParsedLine.Local.Refused(LocalNotice.Usage("/color <name>")), parseLine("/color   "))
        assertEquals(ParsedLine.Local.Refused(LocalNotice.Usage("/rlwrap on|off")), parseLine("/rlwrap"))
    }

    @Test
    fun `a name that is no nick is a wish for it that is not allowed`() {
        assertEquals(ParsedLine.Local.NickNotAllowed(Text.of("*root")), parseLine("/nick *root"))
        assertEquals(ParsedLine.Local.NickNotAllowed(Text.of("ali\u200Bce")), parseLine("/nick ali\u200Bce"))
    }

    @Test
    fun `a color is found by its name in any letter case or picked at random`() {
        assertEquals(ParsedLine.ForClub.ChangeColor(NickColor.BLUE), parseLine("/color Blue"))
        assertEquals(ParsedLine.ForClub.RandomColor, parseLine("/color RANDOM"))
        assertEquals(
            ParsedLine.Local.Refused(LocalNotice.UnknownColor(NickColor.entries.map { it.label })),
            parseLine("/color purple"),
        )
    }

    @Test
    fun `width alone asks and a number sets it and anything else gets the usage`() {
        assertEquals(ParsedLine.Local.AskWidth, parseLine("/width"))
        assertEquals(ParsedLine.Local.SetWidth(60, UserCommand.WIDTH.usage()), parseLine("/width 60"))
        assertEquals(ParsedLine.Local.SetWidth(-5, UserCommand.WIDTH.usage()), parseLine("/width -5"), "the range is the terminal's")
        for (argument in listOf("abc", "12x", "99999999999999999999")) {
            assertEquals(ParsedLine.Local.Refused(LocalNotice.Usage("/width [columns]")), parseLine("/width $argument"), argument)
        }
    }

    @Test
    fun `rlwrap takes on or off in any case and gets the usage for anything else`() {
        assertEquals(ParsedLine.Local.RlwrapOn, parseLine("/rlwrap ON"))
        assertEquals(ParsedLine.Local.RlwrapOff, parseLine("/rlwrap off"))
        assertEquals(ParsedLine.Local.Refused(LocalNotice.Usage("/rlwrap on|off")), parseLine("/rlwrap on off"))
    }

    @Test
    fun `what changes the club is for the club and the rest is answered here`() {
        for (line in listOf("hi", "/nick bob", "/color red", "/color random")) assertIs<ParsedLine.ForClub>(parseLine(line), line)
        for (line in listOf("/nick *x", "/width", "/width 60", "/rlwrap on", "/help", "/quit", "/foo")) {
            assertIs<ParsedLine.Local>(parseLine(line), line)
        }
    }

    @Test
    fun `every command is found by its word`() {
        for (command in UserCommand.entries) {
            assertNotEquals(ParsedLine.Local.Refused(LocalNotice.UnknownCommand(command.word)), parseLine(command.word), command.word)
        }
    }

    @Test
    fun `quit and help ask for themselves whatever follows them`() {
        assertEquals(ParsedLine.Local.Quit, parseLine("/quit now"))
        assertEquals(ParsedLine.Local.Help, parseLine("/help me"))
    }

    @Test
    fun `the usage shows the word and its arguments`() {
        assertEquals(LocalNotice.Usage("/nick <name>"), UserCommand.NICK.usage())
        assertEquals(LocalNotice.Usage("/rlwrap on|off"), UserCommand.RLWRAP.usage())
    }

    @Test
    fun `help lists every command that has a help text and not itself`() {
        for (command in UserCommand.entries) {
            val help = command.help ?: continue
            assertEquals(help, HELP_ENTRIES.single { it.syntax == command.syntax }.help)
        }
        assertTrue(HELP_ENTRIES.none { it.syntax == UserCommand.HELP.syntax })
    }

    @Test
    fun `a line with an at sign is a plain message now that there are no private messages`() {
        assertEquals(ParsedLine.ForClub.Message("@bob szia"), parseLine("@bob szia"))
    }
}
