package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.terminal.Terminal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How a typed line becomes a command, and what each command does. */
class UserCommandTest {
    private val chat = Chat(onEvents = {})
    private val proposed = mutableListOf<ChatCommand>()
    private val user = chat.apply(ChatCommand.Join("SHA256:alice", "alice", "alice#1", NickColor.RED)).let { chat.userOrNull("SHA256:alice")!! }
    private val screen = StringBuilder()
    private val notices = mutableListOf<Notice>()
    private var isQuitRequested = false
    private val context = CommandContext(
        user, Terminal { screen.append(it) },
        propose = { proposed += it; chat.apply(it) },
        pickColor = { NickColor.GREEN },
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
        assertEquals(setOf(UserCommand.NICK, UserCommand.COLOR, UserCommand.MSG, UserCommand.GO, UserCommand.LEAVE, UserCommand.DELETE), UserCommand.entries.filter { it.countsAsMessage }.toSet())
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
            ChatCommand.ChangeNick("SHA256:alice", "ali"),
            ChatCommand.ChangeColor("SHA256:alice", "random", NickColor.GREEN),
        )
        assertEquals(expected, proposed)
        assertEquals("ali", user.profile.nick)
        assertEquals(NickColor.GREEN, user.profile.color)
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

    @Test
    fun `an at sign starts a private message`() {
        assertEquals(TypedLine.Command(UserCommand.MSG, "bob szia te"), parseLine("@bob szia te "))
        assertEquals(TypedLine.Misused(UserCommand.MSG), parseLine("@ "))
    }

    @Test
    fun `a private message is proposed with its nick and text`() {
        type("/msg bob   szia te")
        assertEquals(listOf<ChatCommand>(ChatCommand.SayTo("SHA256:alice", "bob", "szia te")), proposed)
    }

    @Test
    fun `go takes the room it names`() {
        assertEquals(TypedLine.Command(UserCommand.GO, "@bob"), parseLine("/go   @bob "))
        assertEquals(TypedLine.Misused(UserCommand.GO), parseLine("/go"))
    }

    @Test
    fun `go proposes the main room or the private room of a nick`() {
        type("/go #main")
        type("/go #MAIN")
        type("/go @bob")
        type("/go bob")
        type("/go @Őry Béla")
        val expected = listOf<ChatCommand>(
            ChatCommand.GoToMain("SHA256:alice"),
            ChatCommand.GoToMain("SHA256:alice"),
            ChatCommand.GoToPrivate("SHA256:alice", "bob"),
            ChatCommand.GoToPrivate("SHA256:alice", "bob"),
            ChatCommand.GoToPrivate("SHA256:alice", "Őry Béla"),
        )
        assertEquals(expected, proposed)
    }

    @Test
    fun `leave and delete take a private room and rooms takes nothing`() {
        assertEquals(TypedLine.Command(UserCommand.LEAVE, "@bob"), parseLine("/leave  @bob "))
        assertEquals(TypedLine.Command(UserCommand.DELETE, "bob"), parseLine("/delete bob"))
        assertEquals(TypedLine.Misused(UserCommand.LEAVE), parseLine("/leave"))
        assertEquals(TypedLine.Misused(UserCommand.DELETE), parseLine("/delete  "))
        assertEquals(TypedLine.Command(UserCommand.ROOMS, ""), parseLine("/rooms"))
    }

    @Test
    fun `leave delete and rooms propose their commands`() {
        type("/leave @bob")
        type("/leave bob")
        type("/delete @Őry Béla")
        type("/rooms")
        val expected = listOf<ChatCommand>(
            ChatCommand.LeaveRoom("SHA256:alice", "bob"),
            ChatCommand.LeaveRoom("SHA256:alice", "bob"),
            ChatCommand.DeleteRoom("SHA256:alice", "Őry Béla"),
            ChatCommand.ListRooms("SHA256:alice"),
        )
        assertEquals(expected, proposed)
    }

    @Test
    fun `leave or delete of the main room or of nobody shows the usage and proposes nothing`() {
        type("/leave #main")
        type("/leave @")
        type("/delete #lobby")
        assertEquals(listOf(UserCommand.LEAVE.usage(), UserCommand.LEAVE.usage(), UserCommand.DELETE.usage()), notices)
        assertTrue(proposed.isEmpty())
    }

    @Test
    fun `go to any other room or to nobody shows the usage and proposes nothing`() {
        type("/go #lobby")
        type("/go @")
        assertEquals(List(2) { UserCommand.GO.usage() }, notices)
        assertTrue(proposed.isEmpty())
    }

    @Test
    fun `a private message without text shows the usage and proposes nothing`() {
        type("/msg bob")
        assertEquals(listOf(UserCommand.MSG.usage()), notices)
        assertTrue(proposed.isEmpty())
    }
}
