package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.JoinResult
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.terminal.Terminal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How a typed line becomes a command, and what each command does. */
class UserCommandTest {
    private val chat = Chat(onEvents = {}, pickColor = { NickColor.RED })
    private val user = (chat.join("SHA256:alice", "alice") as JoinResult.Joined).user
    private val screen = StringBuilder()
    private val notices = mutableListOf<Notice>()
    private var isQuitRequested = false
    private val context = CommandContext(
        chat, user, Terminal { screen.append(it) },
        write = { notices += it },
        requestQuit = { isQuitRequested = true },
    )

    private fun type(line: String) {
        when (val typed = parseLine(line)) {
            is TypedLine.Command -> typed.command.run(typed.argument, context)
            else -> error("not a command: $typed")
        }
    }

    @Test
    fun `plain text is a message`() = assertEquals(TypedLine.Message("hello /nick"), parseLine("hello /nick"))

    @Test
    fun `a double slash sends a literal slash`() = assertEquals(TypedLine.Message("/etc/passwd"), parseLine("//etc/passwd"))

    @Test
    fun `unknown commands never become messages`() {
        assertEquals(TypedLine.Unknown("/foo"), parseLine("/foo secret"))
        assertEquals(TypedLine.Unknown("/quitter"), parseLine("/quitter"))
        assertEquals(TypedLine.Unknown("/"), parseLine("/"))
    }

    @Test
    fun `a command gets its trimmed argument`() {
        assertEquals(TypedLine.Command(UserCommand.NICK, "Őry Béla"), parseLine("/nick   Őry Béla "))
        assertEquals(TypedLine.Command(UserCommand.WIDTH, ""), parseLine("/width"))
    }

    @Test
    fun `a command without the argument it needs is misused`() {
        assertEquals(TypedLine.Misused(UserCommand.NICK), parseLine("/nick"))
        assertEquals(TypedLine.Misused(UserCommand.COLOR), parseLine("/color   "))
        assertEquals(TypedLine.Misused(UserCommand.RLWRAP), parseLine("/rlwrap"))
    }

    @Test
    fun `every command is found by its word`() {
        for (command in UserCommand.entries) assertEquals(command, (parseLine(command.word + " x") as TypedLine.Command).command)
    }

    @Test
    fun `the usage shows the word and its arguments`() {
        assertEquals(Notice.Usage("/nick <name>"), UserCommand.NICK.usage())
        assertEquals(Notice.Usage("/rlwrap on|off"), UserCommand.RLWRAP.usage())
    }

    @Test
    fun `only the commands that reach the chat count as messages`() {
        assertEquals(setOf(UserCommand.NICK, UserCommand.COLOR), UserCommand.entries.filter { it.countsAsMessage }.toSet())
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
    fun `nick and color change the user`() {
        type("/nick ali")
        type("/color blue")
        assertEquals("ali", user.profile.nick)
        assertEquals(NickColor.BLUE, user.profile.color)
    }

    @Test
    fun `quit asks to quit and help writes the help`() {
        type("/quit")
        type("/help")
        assertTrue(isQuitRequested)
        assertEquals(listOf<Notice>(Notice.Help), notices)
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
}
