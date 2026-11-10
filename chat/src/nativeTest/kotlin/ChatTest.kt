package io.github.dandidev.sshc.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The chat as whoever runs it sees it: sessions, bytes in, text out, and the signals. */
class ChatTest {
    private val chat = Chat()

    private inner class User(nick: String, tryTakeMessage: () -> Boolean = { true }) {
        val screen = StringBuilder()
        var wakeUps = 0
        val session = chat.newSession(
            "SHA256:$nick", nick, { screen.append(it) },
            onEvents = { wakeUps++ },
            tryTakeMessage = tryTakeMessage,
        )

        fun send(text: String) = session.receive(text.encodeToByteArray())

        fun sees(): String {
            session.deliver()
            return screen.toString().also { screen.clear() }
        }
    }

    @Test
    fun `users of one chat see each other's messages`() {
        val alice = User("alice")
        val bob = User("bob")
        alice.session.join()
        bob.session.join()
        alice.send("hi\r")
        assertTrue("hi" in bob.sees())
    }

    @Test
    fun `a user enters the room only when joining`() {
        val alice = User("alice")
        alice.session.join()
        alice.sees()
        User("bob")
        assertEquals("", alice.sees())
    }

    @Test
    fun `events wake the caller once until they are delivered`() {
        val alice = User("alice")
        alice.session.join()
        alice.sees()
        alice.wakeUps = 0
        User("bob").session.join()
        User("carol").session.join()
        assertEquals(1, alice.wakeUps, "two events, one wake-up")
        alice.sees()
        User("dave").session.join()
        assertEquals(2, alice.wakeUps, "a new event after delivering")
    }

    @Test
    fun `a user whose messages keep being refused is flooding`() {
        val alice = User("alice", tryTakeMessage = { false })
        alice.session.join()
        alice.send((1..<MAX_REFUSED_IN_A_ROW).joinToString("") { "m$it\r" })
        assertFalse(alice.session.isFlooding)
        alice.send("last\r")
        assertTrue(alice.session.isFlooding)
    }
}
