package io.github.dandidev.sshc.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The chat as whoever runs it sees it: people let in over a connection, bytes in, text out, and the signals. */
class ChatTest {
    private val chat = Chat()

    private inner class Person(username: String, tryTakeMessage: () -> Boolean = { true }) {
        val connection = FakeConnection()
        var wakeUps = 0
        val user = chat.join(
            username, "SHA256:$username", connection,
            tryTakeMessage = tryTakeMessage,
            onEvents = { wakeUps++ },
        )

        fun send(text: String) {
            connection.userSends(text)
            user.processInput()
        }

        fun sees(): String {
            user.deliver()
            return connection.screen.toString().also { connection.screen.clear() }
        }
    }

    @Test
    fun `people let into one chat see each other's messages`() {
        val alice = Person("alice")
        val bob = Person("bob")
        bob.sees()
        alice.send("hi\r")
        assertTrue("alice" in bob.sees())
        alice.send("there\r")
        assertTrue("there" in bob.sees())
    }

    @Test
    fun `a nick is the name tidied`() {
        val alice = Person("* alice ")
        assertTrue("alice\u001b[0m: " in alice.sees())
        assertFalse(alice.user.hasLeft)
    }

    @Test
    fun `events wake the caller once until they are delivered`() {
        val alice = Person("alice")
        alice.sees()
        alice.wakeUps = 0
        Person("bob")
        Person("carol")
        assertEquals(1, alice.wakeUps, "two events, one wake-up")
        alice.sees()
        Person("dave")
        assertEquals(2, alice.wakeUps, "a new event after delivering")
    }

    @Test
    fun `a name a terminal could act on is refused and never enters`() {
        val bob = Person("bob")
        bob.sees()
        val hostile = Person("ali\u0007ce")
        assertTrue(hostile.user.hasLeft)
        assertEquals(LeaveReason.INVALID_NAME, hostile.user.leaveReason)
        assertEquals("", bob.sees(), "nobody hears of it")
        hostile.user.close()
        assertTrue("this name is not allowed" in hostile.connection.takeSentText())
        assertEquals(1, hostile.connection.closeStatus)
    }

    @Test
    fun `a user whose messages keep being refused leaves for flooding`() {
        val alice = Person("alice", tryTakeMessage = { false })
        alice.send((1..<MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\r" })
        assertNull(alice.user.leaveReason)
        alice.send("last\r")
        assertEquals(LeaveReason.FLOODING, alice.user.leaveReason)
    }
}
