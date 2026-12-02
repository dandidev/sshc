package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.RecordingChat
import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.presence
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.visitlog.VisitLog
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private val PRESENCE = presence("linehandler")
private val FINGERPRINT = fingerprint("linehandler")

// So wide that no reply is wrapped.
private const val WIDTH = 10_000

/** What a person's typed line does to the chat, the screen and the log. */
class LineHandlerTest {
    private val chat = RecordingChat()
    private val written = StringBuilder()
    private val screen = Screen(output = { written.append(it) }).also { it.trySetWidth(WIDTH) }
    private val handler = LineHandler(
        PRESENCE, chat, screen, VisitLog("203.0.113.7:50001", FINGERPRINT),
        pickColor = { NickColor.GREEN },
    )
    private val profile get() = checkNotNull(chat.profileOrNull(PRESENCE))

    @BeforeTest
    fun join() {
        assertIs<Admission.Admitted>(chat.apply(ChatCommand.Join(PRESENCE, FINGERPRINT, "alice", NickColor.RED)))
        chat.applied.clear()
        takeLogged()
        written.clear()
    }

    private fun type(line: String) {
        assertTrue(handler.handle(line), "'$line' ended the visit")
    }

    // What the person is shown as replies since the last call.
    private fun takeScreen(): String = written.toString().also { written.clear() }

    // The replies [lines] as the person gets them, each ended.
    private fun shown(vararg lines: String): String = lines.joinToString("") { "$it\r\n" }

    @Test
    fun `a message is given to the chat and not answered`() {
        type("hello")
        assertEquals(listOf<ChatCommand>(ChatCommand.Say(PRESENCE, "hello")), chat.applied)
        assertEquals("", takeScreen())
    }

    @Test
    fun `nick and color are given to the chat and change the user`() {
        type("/nick ali")
        type("/color random")
        val expected = listOf<ChatCommand>(
            ChatCommand.ChangeNick(PRESENCE, "ali"),
            ChatCommand.ChangeColor(PRESENCE, NickColor.GREEN),
        )
        assertEquals(expected, chat.applied)
        assertEquals("ali", profile.nick)
        assertEquals(NickColor.GREEN, profile.color)
    }

    @Test
    fun `a new nick is told to the room and not as a reply`() {
        type("/nick ali")
        assertEquals("", takeScreen())
    }

    @Test
    fun `a wish for another nick is logged`() {
        type("/nick ali")
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:linehandler 'alice' nick changed to 'ali'"), takeLogged())
    }

    @Test
    fun `each nick that stays is answered with why`() {
        assertIs<Admission.Admitted>(chat.apply(ChatCommand.Join(presence("bob"), fingerprint("bob"), "bob", NickColor.BLUE)))
        type("/nick BOB")
        type("/nick * alice")
        type("/nick alice")
        val notAllowed = "* this name is not allowed (only visible characters, at most 24, no space at either end " +
            "and no * at the start)"
        assertEquals(shown("* name 'BOB' is taken", notAllowed, "* you are already alice"), takeScreen())
    }

    @Test
    fun `a nick wish of someone no longer in the chat is neither answered nor logged`() {
        chat.apply(ChatCommand.LeaveChat(PRESENCE))
        type("/nick ali")
        assertEquals("", takeScreen())
        assertEquals(emptyList(), takeLogged())
    }

    @Test
    fun `a new color is answered with the color`() {
        type("/color blue")
        assertEquals(shown("* color set to blue"), takeScreen())
    }

    @Test
    fun `a color is found by its name in any letter case`() {
        type("/color Blue")
        type("/color PINK")
        val expected = listOf<ChatCommand>(
            ChatCommand.ChangeColor(PRESENCE, NickColor.BLUE),
            ChatCommand.ChangeColor(PRESENCE, NickColor.PINK),
        )
        assertEquals(expected, chat.applied)
    }

    @Test
    fun `random is the color that was picked`() {
        type("/color RANDOM")
        assertEquals(listOf<ChatCommand>(ChatCommand.ChangeColor(PRESENCE, NickColor.GREEN)), chat.applied)
    }

    @Test
    fun `a word that is no color gets the list of colors and gives the chat nothing`() {
        type("/color purple")
        assertEquals(shown("* unknown color — try: red, green, yellow, blue, magenta, cyan, orange, pink"), takeScreen())
        assertTrue(chat.applied.isEmpty())
    }

    @Test
    fun `quit is the person's last line and gives the chat nothing`() {
        assertFalse(handler.handle("/quit"))
        assertTrue(chat.applied.isEmpty())
    }

    @Test
    fun `help writes the help`() {
        type("/help")
        val help = takeScreen()
        for (entry in HELP_ENTRIES) assertTrue(entry.help in help, help)
    }

    @Test
    fun `a misused and an unknown command are answered and give the chat nothing`() {
        type("/nick")
        type("/foo secret")
        assertEquals(shown("* usage: /nick <name>", "* unknown command /foo, try /help"), takeScreen())
        assertTrue(chat.applied.isEmpty())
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
