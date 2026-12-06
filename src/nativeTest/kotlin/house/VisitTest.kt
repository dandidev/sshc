package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.NODE
import io.github.dandidev.sshc.RUN
import io.github.dandidev.sshc.butlerOf
import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.RecordingClub
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.protection.MAX_REFUSED_IN_A_ROW
import io.github.dandidev.sshc.protection.MESSAGE_BURST
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.visitlog.DropReason
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// The widest a terminal lets a user set.
private const val MAX_WIDTH = 10_000
private const val CLEAR = "\r\u001b[K"
private const val CURSOR_POSITION_QUERY = "\u001b7\u001b[999C\u001b[6n\u001b8"

// What the server sends around incoming lines once the prompt is shown: make room above the line being typed,
// write there, and go back to where the user was typing.
private fun insertedAbove(vararg lines: String) =
    "\u001bD".repeat(lines.size) + "\u001b[${lines.size}A\u001b7\r\u001b[${lines.size}L" +
        lines.joinToString("\r\n") + "\u001b8\u001b[${lines.size}B"

/** Whole people sending lines and reading what they see, over fake clients: no threads, SSH or sockets. */
class VisitTest {
    private var now = Duration.ZERO
    private val ssh = FakeSshServer()
    private val club = RecordingClub()
    private val floodGuard = FloodGuard(clock = { now })
    private val alicePrompt = "\u001b[31malice\u001b[0m: "
    private val bobPrompt = "\u001b[31mbob\u001b[0m: "

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    private inner class Client(nick: String, guard: FloodGuard = floodGuard) {
        val client = ssh.client(nick)
        val fingerprint = Fingerprint(client.keyFingerprint, client.shortKeyFingerprint)
            .also { club.apply(ClubCommand.Join(client.id.presence(NODE, RUN), it, nick(nick), NickColor.RED)) }
        private var leaveReason: LeaveReason? = null
        val butler = club.butlerOf(
            ssh, client.id, VisitLog(client.clientAddress, fingerprint),
            Badge(client.id.presence(NODE, RUN), fingerprint, Profile(nick(nick), NickColor.RED)), guard,
        ).also { it.bringNews() }

        fun send(text: String) {
            leaveReason = butler.handle(client.sends(text))
        }

        fun endInput() {
            leaveReason = butler.handle(client.endsInput())
        }

        // What arrived since the last read, once it's delivered.
        fun read(): String {
            butler.bringNews()
            return client.takeSentText()
        }

        val isFlooding: Boolean get() = leaveReason == LeaveReason.Dropped(DropReason.FLOODING)

        val isQuitting: Boolean get() = leaveReason == LeaveReason.Quit
    }

    @Test
    fun `a message reaches the others and not the sender`() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read(); bob.read()
        alice.send("hello\n")
        assertEquals(insertedAbove("\u001b[31malice\u001b[0m: hello"), bob.read())
        assertEquals("$CLEAR$alicePrompt", alice.read())
    }

    @Test
    fun `news that came in the same round is shown before the answer to a command`() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read(); bob.read()
        alice.send("hi\n")
        bob.send("/color blue\n")
        val bluePrompt = "\u001b[34mbob\u001b[0m: "
        assertEquals("\u001b[31malice\u001b[0m: hi\r\n* color set to blue\r\n$CLEAR$bluePrompt", bob.client.takeSentText())
    }

    @Test
    fun `several messages go above the typed line together`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.send("one\ntwo\n")
        assertEquals(insertedAbove("\u001b[31malice\u001b[0m: one", "\u001b[31malice\u001b[0m: two"), bob.read())
    }

    @Test
    fun `a message longer than the width goes above the typed line in as many lines as it takes`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.send("/width 20\n")
        bob.read()
        alice.send("hello there my friend, how are you\n")
        val lines = listOf("\u001b[31malice\u001b[0m: hello there", "my friend, how are", "you")
        assertEquals(insertedAbove(*lines.toTypedArray()), bob.read())
    }

    @Test
    fun `the width is 80 columns until the user sets one`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.send("x".repeat(80 - "alice: ".length) + " y\n")
        assertEquals(insertedAbove("\u001b[31malice\u001b[0m: " + "x".repeat(73), "y"), bob.read())
    }

    @Test
    fun `width with a number replies with the width`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/width 30\n")
        assertEquals("* width set to 30\r\n$CLEAR$alicePrompt", alice.read())
    }

    @Test
    fun `width alone asks the terminal after the new prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/width\n")
        assertEquals("* press Enter to send your terminal size\r\n$CLEAR$alicePrompt$CURSOR_POSITION_QUERY", alice.read())
    }

    @Test
    fun `the terminal's answer sets the width and Enter confirms it`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.send("/width\n")
        bob.read()
        bob.send("\u001b[24;20R")
        assertEquals("", bob.read())
        bob.send("\r")
        assertEquals("* width set to 20\r\n$CLEAR$bobPrompt", bob.read())
        alice.send("hello there my friend\n")
        assertEquals(insertedAbove("\u001b[31malice\u001b[0m: hello there", "my friend"), bob.read())
    }

    @Test
    fun `text after the answer is handled as usual`() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read()
        bob.send("/width\n")
        bob.send("\u001b[24;100Rhi\n")
        assertTrue("* width set to 100" in bob.read())
        assertTrue("hi" in alice.read())
    }

    @Test
    fun `without an answer the next Enter says so and the line still counts`() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read()
        bob.send("/width\n")
        bob.read()
        bob.send("hi\n")
        assertTrue("* your terminal didn't send its size, try /width <columns>" in bob.read())
        assertTrue("hi" in alice.read())
    }

    @Test
    fun `an answer is clamped to the limits`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/width\n")
        alice.send("\u001b[1;${MAX_WIDTH + 1}R\n")
        assertTrue("* width set to $MAX_WIDTH\r\n" in alice.read())
    }

    @Test
    fun `a report nobody asked for changes nothing`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        bob.send("\u001b[24;20R\n")
        assertTrue("width" !in bob.read())
        alice.send("hello there my friend\n")
        assertEquals(insertedAbove("\u001b[31malice\u001b[0m: hello there my friend"), bob.read())
    }

    @Test
    fun `rlwrap replies and the prompt follows`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/rlwrap on\n")
        assertEquals("* rlwrap on\r\n$CLEAR$alicePrompt", alice.read())
        alice.send("/rlwrap off\n")
        assertEquals("* rlwrap off\r\n$CLEAR$alicePrompt", alice.read())
    }

    @Test
    fun `with rlwrap on messages replace the line and the prompt is drawn again`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.send("/rlwrap on\n")
        bob.read()
        alice.send("one\ntwo\n")
        assertEquals("$CLEAR\u001b[31malice\u001b[0m: one\r\n\u001b[31malice\u001b[0m: two\r\n$bobPrompt", bob.read())
    }

    @Test
    fun `with rlwrap on a long message is left to the terminal to wrap`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.send("/width 20\n/rlwrap on\n")
        bob.read()
        alice.send("hello there my friend, how are you\n")
        assertEquals("$CLEAR\u001b[31malice\u001b[0m: hello there my friend, how are you\r\n$bobPrompt", bob.read())
    }

    @Test
    fun `rlwrap off goes back to putting messages above the typed line`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.send("/rlwrap on\n/rlwrap off\n")
        bob.read()
        alice.send("hello\n")
        assertEquals(insertedAbove("\u001b[31malice\u001b[0m: hello"), bob.read())
    }

    @Test
    fun `every typed line counts against the message limit a command too`() {
        val alice = Client("alice")
        alice.read()
        alice.send((1..MESSAGE_BURST + 1).joinToString("") { "/rlwrap on\n" })
        assertTrue("too many messages" in alice.read())
    }

    @Test
    fun `a misused or unknown command counts against the message limit too`() {
        val alice = Client("alice")
        alice.read()
        alice.send((1..MESSAGE_BURST + 1).joinToString("") { "/nick\n/foo\n" })
        assertTrue("too many messages" in alice.read())
    }

    @Test
    fun `joining ends with a prompt`() {
        val alice = Client("alice")
        assertTrue(alice.read().endsWith("commands.\r\n$alicePrompt"))
    }

    @Test
    fun `an empty line gets a new prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send("\r")
        assertEquals("$CLEAR$alicePrompt", alice.read())
    }

    @Test
    fun `an unfinished line gets no prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send("hal")
        assertEquals("", alice.read())
    }

    @Test
    fun `several lines at once get one prompt`() {
        val alice = Client("alice")
        Client("bob")
        alice.read()
        alice.send("one\ntwo\n")
        assertEquals("$CLEAR$alicePrompt", alice.read())
    }

    @Test
    fun `a reply comes before the prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/foo\n")
        assertEquals("* unknown command /foo, try /help\r\n$CLEAR$alicePrompt", alice.read())
    }

    @Test
    fun `a rename is told to the person before the new prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/nick carol\n")
        val seen = alice.read()
        assertTrue(seen.startsWith("* alice ("), seen)
        assertTrue(seen.endsWith("is now \u001b[31mcarol\u001b[0m\r\n$CLEAR\u001b[31mcarol\u001b[0m: "), seen)
    }

    @Test
    fun `a person's own nick change is logged as changed and not by the others who see it`() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.send("/nick carol\n")
        alice.read()
        bob.read()
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' nick changed to 'carol'"), takeLogged())
    }

    @Test
    fun `a nick that is taken is logged as taken`() {
        val alice = Client("alice")
        Client("bob")
        alice.send("/nick bob\n")
        alice.read()
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' nick not changed to 'bob': nick taken"), takeLogged())
    }

    @Test
    fun `a nick that is no nick as it is is told with the rule and logged as not allowed`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/nick ali\u200Bce\n")
        val seen = alice.read()
        // the notice is wrapped to the width of the screen, so its start and its end are looked for
        assertTrue("* this name is not allowed (" in seen && "no * at the start)" in seen, seen)
        assertEquals(
            listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' nick not changed to 'ali\\xe2\\x80\\x8bce': nick not allowed"),
            takeLogged(),
        )
    }

    @Test
    fun `two nick changes that arrive together are each logged with the nick the person had then`() {
        val alice = Client("alice")
        Client("bob")
        alice.send("/nick bob\n/nick carol\n")
        assertEquals(
            listOf(
                "INFO 203.0.113.7:50001 SHA256:alice 'alice' nick not changed to 'bob': nick taken",
                "INFO 203.0.113.7:50001 SHA256:alice 'alice' nick changed to 'carol'",
            ),
            takeLogged(),
        )
    }

    @Test
    fun `a wish for the nick the person has is logged as unchanged`() {
        Client("alice").send("/nick alice\n")
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' nick not changed to 'alice': unchanged"), takeLogged())
    }

    @Test
    fun `a new color changes the prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/color blue\n")
        // The reply comes before the prompt, which shows the new color.
        assertEquals("* color set to blue\r\n$CLEAR\u001b[34malice\u001b[0m: ", alice.read())
    }

    @Test
    fun `quitting leaves no prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/quit\n")
        assertEquals("", alice.read())
    }

    @Test
    fun `being thrown out leaves no prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send((1..MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\n" })
        assertTrue(alice.isFlooding)
        assertTrue(alice.read().endsWith("* disconnected: too many messages\r\n"))
    }

    @Test
    fun `the end of input leaves the prompt line`() {
        val alice = Client("alice")
        alice.read()
        alice.endInput()
        assertEquals("\r\n", alice.read())
    }

    @Test
    fun `several events come out in order`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.send("one\ntwo\n")
        val seen = bob.read()
        assertTrue(seen.indexOf("one") < seen.indexOf("two"), seen)
    }

    @Test
    fun `commands stay private`() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read(); bob.read()
        for (line in listOf("/foo secret", "/nick", "/color", "/help", "/")) alice.send("$line\n")
        assertEquals("", bob.read())
        assertTrue("unknown command /foo" in alice.read())
    }

    @Test
    fun `quit stops the rest of the input`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.send("/quit\nleak\n")
        assertTrue(alice.isQuitting)
        assertEquals("", bob.read())
    }

    @Test
    fun `the end of input counts as a quit`() {
        val alice = Client("alice")
        alice.endInput()
        assertTrue(alice.isQuitting)
    }

    @Test
    fun `a flood is limited and the sender is told`() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read(); bob.read()
        repeat(20) { alice.send("m$it\n") }
        assertEquals(MESSAGE_BURST, bob.read().split("\r\n").count { "alice" in it })
        assertEquals(20 - MESSAGE_BURST, alice.read().split("too many").size - 1)
        now += 1.seconds
        alice.send("back\n")
        assertTrue("back" in bob.read())
    }

    @Test
    fun `flooding on gets the user thrown out`() {
        val alice = Client("alice")
        alice.read()
        alice.send((1..<MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\n" })
        assertFalse(alice.isFlooding)
        alice.send("last\n")
        assertTrue(alice.isFlooding)
        assertTrue("disconnected: too many messages" in alice.read())
    }

    @Test
    fun `an accepted message resets the flood count`() {
        val alice = Client("alice")
        alice.read()
        alice.send((1..<MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\n" })
        now += 1.seconds
        alice.send("accepted\n")
        alice.send("refused again\n")
        assertFalse(alice.isFlooding)
    }

    @Test
    fun `input after a drop is ignored`() {
        val alice = Client("alice")
        Client("bob").read()
        alice.send((1..MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\n" } + "/nick evil\n")
        assertTrue(club.applied.none { it is ClubCommand.ChangeNick }, "a nick change after the drop reached the club")
    }

    @Test
    fun `the flood guard's limits can be set`() {
        val alice = Client("a", FloodGuard(clock = { now }, burst = 1, perSecond = 1.0, maxRefusedInARow = 2))
        alice.send("one\ntwo\nthree\n")
        assertTrue(alice.isFlooding)
    }
}
