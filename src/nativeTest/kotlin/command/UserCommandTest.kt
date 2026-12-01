package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.ChatApi
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.freshChat
import io.github.dandidev.sshc.terminal.Terminal
import io.github.dandidev.sshc.view.Notice
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private val FINGERPRINT = Fingerprint("SHA256:usercommand")

/** How a typed line becomes a command, and what each command does. */
class UserCommandTest {
    private val profile get() = checkNotNull(ChatApi.profileOrNull(FINGERPRINT))

    private val proposed = mutableListOf<ChatCommand>()
    private val screen = StringBuilder()
    private val notices = mutableListOf<Notice>()
    private val context = CommandContext(
        FINGERPRINT, clientAddress = "203.0.113.7:50001", terminal = Terminal { screen.append(it) },
        propose = { proposed += it; ChatApi.apply(it) },
        pickColor = { NickColor.GREEN },
        show = { notices += it },
    )

    // The chat lives as long as the process, so each test starts with a new one.
    @BeforeTest
    fun join() {
        freshChat()
        assertIs<Admission.Admitted>(ChatApi.apply(ChatCommand.Join(FINGERPRINT, "alice", NickColor.RED)))
    }

    private fun type(line: String) {
        when (val typed = parseLine(line)) {
            is ParsedLine.Command -> typed.command.run(typed.argument, context)
            else -> error("not a command: $typed")
        }
    }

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
    fun `help lists every command that has a help text in aligned columns`() {
        val helpColumns = UserCommand.entries.mapNotNull { command ->
            val help = command.help ?: return@mapNotNull null
            val line = HELP_LINES.single { it.startsWith("* ${command.word} ") }
            assertTrue(line.endsWith(help), line)
            line.length - help.length
        }
        assertEquals(1, helpColumns.toSet().size, HELP_LINES.joinToString("\n"))
        assertTrue(HELP_LINES.none { it.startsWith("* ${UserCommand.HELP.word}") })
    }

    @Test
    fun `nick and color are proposed to the log and change the user`() {
        type("/nick ali")
        type("/color random")
        val expected = listOf<ChatCommand>(
            ChatCommand.ChangeNick(FINGERPRINT, "ali"),
            ChatCommand.ChangeColor(FINGERPRINT, NickColor.GREEN),
        )
        assertEquals(expected, proposed)
        assertEquals("ali", profile.nick)
        assertEquals(NickColor.GREEN, profile.color)
    }

    @Test
    fun `a new nick is told to the room and not as a reply`() {
        type("/nick ali")
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `each nick that stays is answered with why`() {
        assertIs<Admission.Admitted>(ChatApi.apply(ChatCommand.Join(Fingerprint("SHA256:bob"), "bob", NickColor.BLUE)))
        type("/nick BOB")
        type("/nick * alice")
        type("/nick alice")
        val expected = listOf(Notice.NickChangeTaken("BOB"), Notice.NickChangeNotAllowed, Notice.NickUnchanged("alice"))
        assertEquals(expected, notices)
    }

    @Test
    fun `a new color is answered with the color`() {
        type("/color blue")
        assertEquals(listOf<Notice>(Notice.ColorChanged(NickColor.BLUE)), notices)
    }

    @Test
    fun `a color is found by its name in any letter case`() {
        type("/color Blue")
        type("/color PINK")
        val expected = listOf<ChatCommand>(
            ChatCommand.ChangeColor(FINGERPRINT, NickColor.BLUE),
            ChatCommand.ChangeColor(FINGERPRINT, NickColor.PINK),
        )
        assertEquals(expected, proposed)
    }

    @Test
    fun `random is the color that was picked`() {
        type("/color RANDOM")
        assertEquals(listOf<ChatCommand>(ChatCommand.ChangeColor(FINGERPRINT, NickColor.GREEN)), proposed)
    }

    @Test
    fun `a word that is no color gets the list of colors and proposes nothing`() {
        type("/color purple")
        assertEquals(listOf<Notice>(Notice.UnknownColor(NickColor.entries.map { it.label })), notices)
        assertTrue(proposed.isEmpty())
    }

    @Test
    fun `only quit ends the visit and help writes the help`() {
        type("/quit")
        type("/help")
        assertTrue(UserCommand.QUIT.endsVisit)
        assertTrue(UserCommand.entries.filter { it != UserCommand.QUIT }.none { it.endsVisit })
        assertEquals(listOf<Notice>(Notice.Help(HELP_LINES)), notices)
    }

    @Test
    fun `width sets it and asks alone and shows the usage for anything else`() {
        type("/width 60")
        type("/width")
        assertEquals("* width set to 60\r\n* press Enter to send your terminal size\r\n", screen.toString())
        for (argument in listOf("0", "10001", "-5", "abc", "12x", "99999999999999999999")) type("/width $argument")
        assertEquals(List(6) { UserCommand.WIDTH.usage() }, notices)
    }

    @Test
    fun `rlwrap takes on or off in any case and shows the usage for anything else`() {
        type("/rlwrap ON")
        type("/rlwrap off")
        assertEquals("* rlwrap on\r\n* rlwrap off\r\n", screen.toString())
        type("/rlwrap maybe")
        type("/rlwrap on off")
        assertEquals(List(2) { UserCommand.RLWRAP.usage() }, notices)
    }

    @Test
    fun `a line with an at sign is a plain message now that there are no private messages`() {
        assertEquals(ParsedLine.Message("@bob szia"), parseLine("@bob szia"))
    }
}
