package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Whole users sending lines and reading, without threads, SSH or sockets. */
class ChatSessionTest {
    private val hub = Hub()
    private var now = Duration.ZERO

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
        assertEquals("\u001b[31malice\u001b[0m: hello\r\n", bob.read())
        assertEquals("", alice.read())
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
        assertTrue(alice.session.quitRequested)
        assertEquals("", bob.read())
    }

    @Test
    fun `the end of input counts as a quit`() {
        val alice = Client("alice")
        alice.session.endOfInput()
        assertTrue(alice.session.quitRequested)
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
