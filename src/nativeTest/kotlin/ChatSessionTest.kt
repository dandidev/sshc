package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Whole users typing and reading, without threads, SSH or sockets. */
class ChatSessionTest {
    private val hub = Hub()
    private var now = Duration.ZERO

    private inner class Client(nick: String, columns: Int = 80) {
        val screen = StringBuilder()
        val user = ChatUser("SHA256:$nick", Profile(nick, ChatColor.RED))
        val terminal = Terminal({ screen.append(it) }, { user.profile }, columns)
        val session = ChatSession(user, hub, terminal, { now }).also { it.join(); it.deliver() }

        fun type(text: String) = session.receive(text.encodeToByteArray())

        // What arrived since the last read, once it's delivered.
        fun read(): String {
            session.deliver()
            return screen.toString().also { screen.clear() }
        }
    }

    @Test
    fun messageReachesTheOtherUserAboveTheirInput() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read(); bob.read()
        bob.type("half")
        bob.read()
        alice.type("hello\r")
        assertEquals(
            "\r\u001b[J\u001b[31malice\u001b[0m: hello\r\n\u001b[31mbob\u001b[0m: half",
            bob.read(),
        )
    }

    @Test
    fun commandsStayPrivate() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read(); bob.read()
        for (line in listOf("/foo secret", "/nick", "/color", "/help", "/")) alice.type("$line\r")
        assertEquals("", bob.read())
    }

    @Test
    fun renamedPromptShowsAtOnce() {
        val alice = Client("alice")
        alice.read()
        alice.type("/nick carol\r")
        assertTrue(alice.read().endsWith("\u001b[31mcarol\u001b[0m: "))
    }

    @Test
    fun quitStopsTheRestOfTheInput() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.type("/quit\rleak\r")
        assertTrue(alice.session.quitRequested)
        assertEquals("", bob.read())
    }

    @Test
    fun controlKeysQuitWithoutSendingHalfALine() {
        for (key in listOf("\u0003", "\u0004")) {
            val alice = Client("a$key".filter(::isDisplayable))
            val bob = Client("b$key".filter(::isDisplayable))
            bob.read()
            assertFalse(alice.session.quitRequested)
            alice.type("half$key")
            assertTrue(alice.session.quitRequested)
            assertEquals("", bob.read())
            alice.session.leave(); bob.session.leave()
        }
    }

    @Test
    fun floodIsLimitedAndTheSenderIsTold() {
        val alice = Client("alice")
        val bob = Client("bob")
        alice.read(); bob.read()
        repeat(20) { alice.type("m$it\r") }
        assertEquals(MESSAGE_BURST, bob.read().split("\r\n").count { "alice" in it })
        assertEquals(20 - MESSAGE_BURST, alice.read().split("too many").size - 1)
        now += 3.seconds
        alice.type("back\r")
        assertTrue("back" in bob.read())
    }

    @Test
    fun floodingOnGetsTheUserThrownOut() {
        val alice = Client("alice")
        alice.read()
        alice.type((1..MESSAGE_BURST + MAX_REFUSED_IN_A_ROW - 1).joinToString("") { "m$it\r" })
        assertEquals(null, alice.session.dropReason)
        alice.type("last\r")
        assertEquals(DropReason.FLOODING, alice.session.dropReason)
        assertTrue("disconnected: too many messages" in alice.read())
    }

    @Test
    fun anAcceptedMessageResetsTheFloodCount() {
        val alice = Client("alice")
        alice.read()
        alice.type((1..MESSAGE_BURST + MAX_REFUSED_IN_A_ROW - 1).joinToString("") { "m$it\r" })
        now += 1.seconds
        alice.type("accepted\r")
        alice.type("refused again\r")
        assertEquals(null, alice.session.dropReason)
    }

    @Test
    fun inputAfterADropIsIgnored() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.type((1..MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\r" } + "/nick evil\r")
        assertEquals("alice", alice.user.profile.nick)
    }

    @Test
    fun longLineIsCapped() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.type("x".repeat(MAX_LINE_LENGTH + 500) + "\r")
        assertEquals(MAX_LINE_LENGTH, bob.read().count { it == 'x' })
    }

    @Test
    fun wrappedInputIsClearedOverAllItsRows() {
        val alice = Client("alice", columns = 20)
        val bob = Client("bob")
        alice.read(); bob.read()
        alice.type("x".repeat(50)) // 7 columns of prompt + 50 = rows 0, 1, 2
        alice.read()
        bob.type("hi\r")
        assertTrue(alice.read().startsWith("\u001b[2A\r\u001b[J"))
    }

    @Test
    fun resizeChangesHowTheInputIsCleared() {
        val alice = Client("alice", columns = 20)
        val bob = Client("bob")
        alice.read(); bob.read()
        alice.type("x".repeat(50))
        alice.read()
        alice.session.resize(100)
        bob.type("hi\r")
        assertTrue(alice.read().startsWith("\r\u001b[J"))
    }

    @Test
    fun backspaceRedrawsWithoutTheLastCharacter() {
        val alice = Client("alice")
        alice.read()
        alice.type("a😀")
        alice.read()
        alice.type("\u007f")
        assertEquals("\r\u001b[J\u001b[31malice\u001b[0m: a", alice.read())
    }

    @Test
    fun multiByteCharacterSplitAcrossReadsArrivesWhole() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        val bytes = "á\r".encodeToByteArray()
        alice.session.receive(bytes.copyOfRange(0, 1))
        alice.session.receive(bytes.copyOfRange(1, bytes.size))
        assertTrue(": á\r\n" in bob.read())
    }

    @Test
    fun arrowKeysLeaveNoTrace() {
        val alice = Client("alice")
        val bob = Client("bob")
        bob.read()
        alice.type("\u001b[Ahello\r")
        assertTrue(": hello\r\n" in bob.read())
    }
}
