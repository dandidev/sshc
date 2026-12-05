package io.github.dandidev.sshc.screen

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Profile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val CLEAR = "\r\u001b[K"
private const val ALICE_PROMPT = "\u001b[31malice\u001b[0m: "
private const val CURSOR_POSITION_QUERY = "\u001b7\u001b[999C\u001b[6n\u001b8"

/** The module's one way in, as whoever uses it sees it: what is typed goes in, and what a person reads comes out. */
class ScreenApiTest {
    private val written = StringBuilder()
    private var profile = Profile(nick("alice"), NickColor.RED)
    private val screen = Screen(output = { written.append(it) }, profile = { profile })

    private fun take(): String = written.toString().also { written.clear() }

    // Returns the lines the screen passes on for [text], all of them wanted.
    private fun type(text: String): List<String> {
        val lines = mutableListOf<String>()
        screen.read(text.encodeToByteArray()) { lines.add(it) }
        return lines
    }

    @Test
    fun `typed lines are passed on and followed by the prompt of the person`() {
        assertEquals(listOf("one", "two"), type("one\r\ntwo\r\n"))
        assertEquals("$CLEAR$ALICE_PROMPT", take())
    }

    @Test
    fun `the prompt is how the person looks after the lines`() {
        screen.read("rename\r".encodeToByteArray()) {
            profile = Profile(nick("carol"), NickColor.RED)
            true
        }
        assertEquals("$CLEAR\u001b[31mcarol\u001b[0m: ", take())
    }

    @Test
    fun `what happens in the club is shown with the prompt before the first one and above the typed line after`() {
        screen.show(listOf(ClubEvent.Welcome(profile)))
        assertEquals("Welcome, \u001b[31malice\u001b[0m! Type /help for commands.\r\n$ALICE_PROMPT", take())
        screen.show(listOf(ClubEvent.Said(profile, "hi")))
        val above = take()
        assertTrue(above.startsWith("\u001bD") && "hi" in above, above)
    }

    @Test
    fun `a notice is told as a reply where the cursor is`() {
        screen.tell(LocalNotice.UnknownCommand("/foo"))
        assertEquals("* unknown command /foo, try /help\r\n", take())
    }

    @Test
    fun `a join that waits and one that is given up are told`() {
        screen.tell(LocalNotice.WaitingToJoin)
        assertEquals("* waiting to join\r\n", take())
        screen.tell(LocalNotice.JoinTimedOut)
        assertEquals("* could not join, try again later\r\n", take())
    }

    @Test
    fun `what becomes of a waiting line is told`() {
        screen.tell(LocalNotice.Waiting("hi"))
        screen.tell(LocalNotice.Sent("hi"))
        screen.tell(LocalNotice.NotConfirmed("hi"))
        screen.tell(LocalNotice.ClubLost)
        val expected = "* waiting: hi\r\n* sent: hi\r\n* not confirmed: hi\r\n" +
            "* lost contact with the club, please connect again\r\n"
        assertEquals(expected, take())
    }

    @Test
    fun `a message of the person's own shows nothing`() {
        screen.reply(listOf(ClubEvent.MessageSaid))
        screen.show(listOf(ClubEvent.MessageSaid))
        assertEquals("", take())
    }

    @Test
    fun `the end starts on a line of its own with its notice if it has one`() {
        screen.end(LocalNotice.ShuttingDown)
        assertEquals("\r\n* server shutting down\r\n", take())
        screen.end()
        assertEquals("\r\n", take())
    }

    @Test
    fun `someone without a profile is told a notice and given an empty prompt`() {
        val refused = Screen(output = { written.append(it) })
        refused.reply(listOf(ClubEvent.JoinRefused(JoinRefusal.AlreadyIn)))
        take()
        refused.read("x\r".encodeToByteArray()) { true }
        assertEquals(CLEAR, take())
    }

    @Test
    fun `a width in range is set and confirmed and one out of range is not told of`() {
        assertTrue(screen.trySetWidth(60))
        assertEquals("* width set to 60\r\n", take())
        assertFalse(screen.trySetWidth(0))
        assertEquals("", take())
    }

    @Test
    fun `asking for the width tells to press Enter and then what the terminal answered`() {
        screen.askWidth()
        assertEquals("* press Enter to send your terminal size\r\n", take())
        type("\r")
        assertTrue(take().endsWith(CURSOR_POSITION_QUERY))
        type("\u001b[1;50R\r")
        assertEquals("* width set to 50\r\n$CLEAR$ALICE_PROMPT", take())
    }

    @Test
    fun `a width that never came is told with how to set it`() {
        screen.askWidth()
        type("\r")
        take()
        type("\r")
        assertEquals("* your terminal didn't send its size, try /width <columns>\r\n$CLEAR$ALICE_PROMPT", take())
    }

    @Test
    fun `rlwrap is turned on and off and each is confirmed`() {
        type("\r")
        take()
        screen.turnRlwrapOn()
        assertEquals("* rlwrap on\r\n", take())
        screen.show(listOf(ClubEvent.Said(profile, "hi")))
        assertTrue(take().startsWith(CLEAR), "the typed line was kept")
        screen.turnRlwrapOff()
        assertEquals("* rlwrap off\r\n", take())
        screen.show(listOf(ClubEvent.Said(profile, "hi")))
        assertTrue(take().startsWith("\u001bD"))
    }
}
