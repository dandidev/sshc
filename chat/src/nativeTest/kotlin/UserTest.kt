package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.NickColor
import io.github.dandidev.sshc.chat.internal.CRLF
import io.github.dandidev.sshc.chat.internal.MAX_WIDTH
import io.github.dandidev.sshc.chat.internal.Profile
import io.github.dandidev.sshc.chat.internal.Room
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val CLEAR = "\r\u001b[K"
private const val CURSOR_POSITION_QUERY = "\u001b7\u001b[999C\u001b[6n\u001b8"
private const val MESSAGE_BURST = 8

/** Stands in for the caller's rate limit: [left] messages may go out, and a test can add more. */
private class MessageAllowance(var left: Int = MESSAGE_BURST) {
    fun tryTake(): Boolean {
        if (left == 0) return false
        left--
        return true
    }
}

// What the server sends around incoming lines once the prompt is shown: make room above the line being typed,
// write there, and go back to where the user was typing.
private fun insertedAbove(vararg lines: String) =
    "\u001bD".repeat(lines.size) + "\u001b[${lines.size}A\u001b7\r\u001b[${lines.size}L" +
        lines.joinToString("\r\n") + "\u001b8\u001b[${lines.size}B"

/** Whole users sending lines, reading, and leaving, over a fake connection: no threads, SSH or sockets. */
class UserTest {
    private val room = Room()
    private val alicePrompt = "\u001b[31malice\u001b[0m: "
    private val bobPrompt = "\u001b[31mbob\u001b[0m: "

    private inner class Client(nick: String) {
        val connection = FakeConnection()
        val screen = connection.screen
        val allowance = MessageAllowance()
        val user = User("SHA256:$nick", Profile(nick, NickColor.RED), room, connection, allowance::tryTake, onEvents = {})
            .also { it.join(); it.deliver() }

        fun send(text: String) = user.receive(text.encodeToByteArray())

        // What arrived since the last read, once it's delivered.
        fun read(): String {
            user.deliver()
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
    fun `rlwrap is outside the message limit`() {
        val alice = Client("alice")
        alice.read()
        alice.send((1..MESSAGE_BURST + 1).joinToString("") { "/rlwrap on\n" })
        assertTrue("too many messages" !in alice.read())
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
        assertTrue(alice.user.isFlooding)
        assertTrue(alice.read().endsWith("* disconnected: too many messages\r\n"))
    }

    @Test
    fun `the end of input leaves the prompt line once`() {
        val alice = Client("alice")
        alice.read()
        alice.user.handleInputEnd()
        alice.user.handleInputEnd()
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
        assertTrue(alice.user.isQuitRequested)
        assertEquals("", bob.read())
    }

    @Test
    fun `the end of input counts as a quit`() {
        val alice = Client("alice")
        alice.user.handleInputEnd()
        assertTrue(alice.user.isQuitRequested)
    }

    @Test
    fun `a flood is limited and the sender is told`() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read(); bob.read()
        repeat(20) { alice.send("m$it\n") }
        assertEquals(MESSAGE_BURST, bob.read().split(CRLF).count { "alice" in it })
        assertEquals(20 - MESSAGE_BURST, alice.read().split("too many").size - 1)
        alice.allowance.left += 1
        alice.send("back\n")
        assertTrue("back" in bob.read())
    }

    @Test
    fun `flooding on gets the user thrown out`() {
        val alice = Client("alice")
        alice.read()
        alice.send((1..<MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\n" })
        assertFalse(alice.user.isFlooding)
        alice.send("last\n")
        assertTrue(alice.user.isFlooding)
        assertTrue("disconnected: too many messages" in alice.read())
    }

    @Test
    fun `an accepted message resets the flood count`() {
        val alice = Client("alice")
        alice.read()
        alice.send((1..<MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\n" })
        alice.allowance.left += 1
        alice.send("accepted\n")
        alice.send("refused again\n")
        assertFalse(alice.user.isFlooding)
    }

    @Test
    fun `input after a drop is ignored`() {
        val alice = Client("alice")
        Client("bob").read()
        alice.send((1..MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\n" } + "/nick evil\n")
        assertEquals("alice", alice.user.profile.nick)
    }

    @Test
    fun `the refused messages before flooding can be set per user`() {
        val user = User(
            "SHA256:a", Profile("a", NickColor.RED), room, FakeConnection(),
            MessageAllowance(left = 1)::tryTake, onEvents = {}, maxRefusedInARow = 2,
        )
        user.join()
        user.receive("one\ntwo\nthree\n".encodeToByteArray())
        assertTrue(user.isFlooding)
    }

    // A user who has quit: the connection was told, and is to close.
    private fun quitting(): Client {
        val alice = Client("alice")
        alice.connection.userSends("/quit\r")
        alice.user.processInput()
        alice.user.sendOutput()
        assertEquals(0, alice.connection.quitStatus, "quitting")
        alice.connection.takeSentText()
        return alice
    }

    @Test
    fun `what came over the connection reaches the room`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.connection.userSends("hello\r")
        alice.user.processInput()
        assertTrue("hello" in bob.read())
    }

    @Test
    fun `what was sent before the end of input still counts and the end is a quit`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.connection.userSends("hello\r")
        alice.connection.userEndsInput()
        alice.user.processInput()
        alice.user.sendOutput()
        assertTrue("hello" in bob.read())
        assertEquals(0, alice.connection.quitStatus)
    }

    @Test
    fun `the output goes out over the connection`() {
        val alice = Client("alice")
        alice.user.sendOutput()
        assertTrue("Welcome" in alice.connection.takeSentText())
    }

    @Test
    fun `a user who leaves too much output unread leaves for not reading`() {
        val alice = Client("alice")
        alice.connection.overflow = LeaveReason.NOT_READING
        alice.user.sendOutput()
        assertEquals(LeaveReason.NOT_READING, alice.user.leaveReason)
        assertTrue(alice.user.hasLeft)
    }

    @Test
    fun `too much input makes the user leave and tells them why once`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.connection.overflow = LeaveReason.INPUT_OVERFLOW
        alice.connection.userSends("lost\r")
        alice.user.processInput()
        alice.user.processInput()
        assertEquals(LeaveReason.INPUT_OVERFLOW, alice.user.leaveReason)
        assertFalse("lost" in bob.read(), "nothing after the overflow reaches the room")
        alice.user.close()
        val sent = alice.connection.takeSentText()
        assertEquals(1, sent.split("too much input").size - 1, sent)
    }

    @Test
    fun `a quit ends when the connection has ended`() {
        val alice = quitting()
        alice.user.refresh()
        assertFalse(alice.user.hasLeft, "while the connection closes")
        alice.connection.hasEnded = true
        alice.user.refresh()
        assertEquals(LeaveReason.QUIT, alice.user.leaveReason)
    }

    @Test
    fun `a lost connection makes the user leave and the others see it`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.connection.hasEnded = true
        alice.user.refresh()
        assertEquals(LeaveReason.CONNECTION_LOST, alice.user.leaveReason)
        assertTrue(bob.read().contains(Regex("alice.* left")))
    }

    @Test
    fun `closing closes the connection without an exit status`() {
        val alice = Client("alice")
        alice.user.close()
        assertTrue(alice.connection.isClosed)
        assertEquals(null, alice.connection.closeStatus)
        assertTrue(alice.user.isClosed)
        assertTrue(alice.user.hasLeft, "or whoever runs the chat would serve a freed connection")
    }

    @Test
    fun `no events are delivered during a quit`() {
        val alice = quitting()
        val bob = Client("bob")
        alice.screen.clear()
        bob.send("hi\n")
        alice.user.deliver()
        assertEquals("", alice.screen.toString(), "nothing delivered")
    }

    @Test
    fun `a connection that has ended doesn't begin a quit`() {
        val alice = Client("alice")
        alice.connection.userSends("/quit\r")
        alice.user.processInput()
        alice.connection.hasEnded = true
        alice.user.sendOutput()
        assertEquals(null, alice.connection.quitStatus)
        assertTrue(alice.user.hasLeft)
    }

    @Test
    fun `input still waiting after closing is ignored`() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.connection.userSends("hello\r")
        alice.user.close()
        alice.user.processInput()
        assertFalse("hello" in bob.read())
    }

    @Test
    fun `a later reason to leave replaces an earlier one`() {
        val alice = Client("alice")
        alice.connection.overflow = LeaveReason.INPUT_OVERFLOW
        alice.user.processInput()
        alice.connection.overflow = LeaveReason.NOT_READING
        alice.user.sendOutput()
        assertEquals(LeaveReason.NOT_READING, alice.user.leaveReason)
    }

    @Test
    fun `a connection that ends keeps the reason to leave`() {
        val alice = Client("alice")
        alice.connection.overflow = LeaveReason.INPUT_OVERFLOW
        alice.user.processInput()
        alice.connection.hasEnded = true
        alice.user.refresh()
        assertEquals(LeaveReason.INPUT_OVERFLOW, alice.user.leaveReason)
    }

    @Test
    fun `a shutdown tells the user and closes the connection`() {
        val alice = Client("alice")
        alice.user.shutDown()
        assertTrue("server shutting down" in alice.connection.takeSentText())
        assertTrue(alice.connection.isClosed)
    }
}
