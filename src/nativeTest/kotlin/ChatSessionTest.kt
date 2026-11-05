package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val CLEAR = "\r\u001b[K"

// What the server sends around incoming lines once the prompt is shown: make room above the line being typed,
// write there, and go back to where the user was typing.
private fun insertedAbove(vararg lines: String) =
    "\u001bD".repeat(lines.size) + "\u001b[${lines.size}A\u001b7\r\u001b[${lines.size}L" +
        lines.joinToString("\r\n") + "\u001b8\u001b[${lines.size}B"

/** Whole users sending lines and reading, without threads, SSH or sockets. */
class ChatSessionTest {
    private val hub = Hub()
    private var now = Duration.ZERO
    private val alicePrompt = "\u001b[31malice\u001b[0m: "
    private val bobPrompt = "\u001b[31mbob\u001b[0m: "

    private inner class Client(nick: String) {
        val screen = StringBuilder()
        val user = ChatUser("SHA256:$nick", Profile(nick, ChatColor.RED))
        val session = ChatSession(user, hub, { screen.append(it) }, { now }).also { it.join(); it.deliver() }

        fun send(text: String) = session.receive(text.encodeToByteArray())

        // What arrived since the last read, once it's delivered.
        fun read(): String {
            session.deliver()
            return screen.toString().also { screen.clear() }
        }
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
    fun `several messages go above the typed line together`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.send("one\ntwo\n")
        assertEquals(insertedAbove("\u001b[31malice\u001b[0m: one", "\u001b[31malice\u001b[0m: two"), bob.read())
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
    fun `a rename changes the prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/nick carol\n")
        val seen = alice.read()
        assertTrue(seen.startsWith("$CLEAR\u001b[31mcarol\u001b[0m: "), seen)
        assertTrue("\u001b7\r\u001b[1L* alice (" in seen, seen)
        assertTrue(seen.endsWith("is now \u001b[31mcarol\u001b[0m\u001b8\u001b[1B"), seen)
    }

    @Test
    fun `a new color changes the prompt`() {
        val alice = Client("alice")
        alice.read()
        alice.send("/color blue\n")
        val seen = alice.read()
        assertTrue(seen.startsWith("$CLEAR\u001b[34malice\u001b[0m: "), seen)
        assertTrue("color set to blue" in seen, seen)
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
        assertEquals(DropReason.FLOODING, alice.session.dropReason)
        assertTrue(alice.read().endsWith("${DropReason.FLOODING.userMessage}\r\n"))
    }

    @Test
    fun `the end of input leaves the prompt line once`() {
        val alice = Client("alice")
        alice.read()
        alice.session.handleInputEnd()
        alice.session.handleInputEnd()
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
        assertTrue(alice.session.isQuitRequested)
        assertEquals("", bob.read())
    }

    @Test
    fun `the end of input counts as a quit`() {
        val alice = Client("alice")
        alice.session.handleInputEnd()
        assertTrue(alice.session.isQuitRequested)
    }

    @Test
    fun `a flood is limited and the sender is told`() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read(); bob.read()
        repeat(20) { alice.send("m$it\n") }
        assertEquals(MESSAGE_BURST, bob.read().split(CRLF).count { "alice" in it })
        assertEquals(20 - MESSAGE_BURST, alice.read().split("too many").size - 1)
        now += 3.seconds
        alice.send("back\n")
        assertTrue("back" in bob.read())
    }

    @Test
    fun `flooding on gets the user thrown out`() {
        val alice = Client("alice")
        alice.read()
        alice.send((1..<MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\n" })
        assertEquals(null, alice.session.dropReason)
        alice.send("last\n")
        assertEquals(DropReason.FLOODING, alice.session.dropReason)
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
        assertEquals(null, alice.session.dropReason)
    }

    @Test
    fun `input after a drop is ignored`() {
        val alice = Client("alice")
        Client("bob").read()
        alice.send((1..MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\n" } + "/nick evil\n")
        assertEquals("alice", alice.user.profile.nick)
    }

    @Test
    fun `limits can be set per session`() {
        val user = ChatUser("SHA256:a", Profile("a", ChatColor.RED))
        val session = ChatSession(user, hub, {}, { now }, messageBurst = 1, messagesPerSecond = 1.0, maxRefusedInARow = 2)
        session.join()
        session.receive("one\ntwo\nthree\n".encodeToByteArray())
        assertEquals(DropReason.FLOODING, session.dropReason)
    }
}
