package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.screen.Notice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How a typed line is read, and what is known of each command. */
class UserCommandTest {
    @Test
    fun `plain text is a message`() = assertEquals(ParsedLine.Message("hello /nick"), parseLine("hello /nick"))

    @Test
    fun `a double slash sends a literal slash`() = assertEquals(ParsedLine.Message("/etc/passwd"), parseLine("//etc/passwd"))

    @Test
    fun `unknown commands never become messages`() {
        assertEquals(ParsedLine.Unknown("/foo"), parseLine("/foo secret"))
        assertEquals(ParsedLine.Unknown("/quitter"), parseLine("/quitter"))
        assertEquals(ParsedLine.Unknown("/"), parseLine("/"))
    }

    @Test
    fun `a command gets its trimmed argument`() {
        assertEquals(ParsedLine.Command(UserCommand.NICK, "Őry Béla"), parseLine("/nick   Őry Béla "))
        assertEquals(ParsedLine.Command(UserCommand.WIDTH, ""), parseLine("/width"))
    }

    @Test
    fun `a command without the argument it needs is misused`() {
        assertEquals(ParsedLine.Misused(UserCommand.NICK), parseLine("/nick"))
        assertEquals(ParsedLine.Misused(UserCommand.COLOR), parseLine("/color   "))
        assertEquals(ParsedLine.Misused(UserCommand.RLWRAP), parseLine("/rlwrap"))
    }

    @Test
    fun `every command is found by its word`() {
        for (command in UserCommand.entries) assertEquals(command, (parseLine(command.word + " x") as ParsedLine.Command).command)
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
    fun `only quit ends the visit`() {
        assertEquals(listOf(UserCommand.QUIT), UserCommand.entries.filter { it.endsVisit })
    }

    @Test
    fun `a line with an at sign is a plain message now that there are no private messages`() {
        assertEquals(ParsedLine.Message("@bob szia"), parseLine("@bob szia"))
    }
}
