package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.screen.Notice
import io.github.dandidev.sshc.text.Text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** How a typed line is read, and what is known of each command. */
class UserCommandTest {
    @Test
    fun `plain text is a message`() = assertEquals(ParsedLine.Message("hello /nick"), parseLine("hello /nick"))

    @Test
    fun `a double slash sends a literal slash`() = assertEquals(ParsedLine.Message("/etc/passwd"), parseLine("//etc/passwd"))

    @Test
    fun `unknown commands never become messages`() {
        assertEquals(ParsedLine.Refused(Notice.UnknownCommand("/foo")), parseLine("/foo secret"))
        assertEquals(ParsedLine.Refused(Notice.UnknownCommand("/quitter")), parseLine("/quitter"))
        assertEquals(ParsedLine.Refused(Notice.UnknownCommand("/")), parseLine("/"))
    }

    @Test
    fun `a command gets its trimmed argument`() {
        assertEquals(ParsedLine.ChangeNick(nick("Őry Béla")), parseLine("/nick   Őry Béla "))
    }

    @Test
    fun `a command without the argument it needs is refused with its usage`() {
        assertEquals(ParsedLine.Refused(Notice.Usage("/nick <name>")), parseLine("/nick"))
        assertEquals(ParsedLine.Refused(Notice.Usage("/color <name>")), parseLine("/color   "))
        assertEquals(ParsedLine.Refused(Notice.Usage("/rlwrap on|off")), parseLine("/rlwrap"))
    }

    @Test
    fun `a name that is no nick is a wish for it that is not allowed`() {
        assertEquals(ParsedLine.NickNotAllowed(Text.of("*root")), parseLine("/nick *root"))
        assertEquals(ParsedLine.NickNotAllowed(Text.of("ali\u200Bce")), parseLine("/nick ali\u200Bce"))
    }

    @Test
    fun `a color is found by its name in any letter case or picked at random`() {
        assertEquals(ParsedLine.ChangeColor(NickColor.BLUE), parseLine("/color Blue"))
        assertEquals(ParsedLine.RandomColor, parseLine("/color RANDOM"))
        assertEquals(
            ParsedLine.Refused(Notice.UnknownColor(NickColor.entries.map { it.label })),
            parseLine("/color purple"),
        )
    }

    @Test
    fun `width alone asks and a number sets it and anything else gets the usage`() {
        assertEquals(ParsedLine.AskWidth, parseLine("/width"))
        assertEquals(ParsedLine.SetWidth(60), parseLine("/width 60"))
        assertEquals(ParsedLine.SetWidth(-5), parseLine("/width -5"), "the range is the terminal's")
        for (argument in listOf("abc", "12x", "99999999999999999999")) {
            assertEquals(ParsedLine.Refused(Notice.Usage("/width [columns]")), parseLine("/width $argument"), argument)
        }
    }

    @Test
    fun `rlwrap takes on or off in any case and gets the usage for anything else`() {
        assertEquals(ParsedLine.RlwrapOn, parseLine("/rlwrap ON"))
        assertEquals(ParsedLine.RlwrapOff, parseLine("/rlwrap off"))
        assertEquals(ParsedLine.Refused(Notice.Usage("/rlwrap on|off")), parseLine("/rlwrap on off"))
    }

    @Test
    fun `every command is found by its word`() {
        for (command in UserCommand.entries) {
            assertNotEquals(ParsedLine.Refused(Notice.UnknownCommand(command.word)), parseLine(command.word), command.word)
        }
    }

    @Test
    fun `quit and help ask for themselves whatever follows them`() {
        assertEquals(ParsedLine.Quit, parseLine("/quit now"))
        assertEquals(ParsedLine.Help, parseLine("/help me"))
    }

    @Test
    fun `the usage shows the word and its arguments`() {
        assertEquals(Notice.Usage("/nick <name>"), UserCommand.NICK.usage())
        assertEquals(Notice.Usage("/rlwrap on|off"), UserCommand.RLWRAP.usage())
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
        assertEquals(ParsedLine.Message("@bob szia"), parseLine("@bob szia"))
    }
}
