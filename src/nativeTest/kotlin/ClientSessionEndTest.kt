package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.JoinResult
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.ClientOverflow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** How a visit ends, and why: the program's decisions over a fake client and a real chat. */
class ClientSessionEndTest {
    private val chat = Chat(onEvents = {})
    private val client = FakeSshClient("alice")

    // Another person in the chat, to see what reaches it.
    private val bob = join("bob").also { it.takeEvents() }

    private fun join(username: String): User = (chat.join("SHA256:$username", username) as JoinResult.Joined).user

    private fun connect() = ClientSession(client, join("alice"), chat, FloodGuard(clock = { Duration.ZERO }), floodKey = "alice")

    // The messages bob was shown since the last call.
    private fun bobHeard(): List<String> = bob.takeEvents().filterIsInstance<ChatEvent.Said>().map { it.text }

    // A session whose person has quit: the client was told, and is to close the connection.
    private fun quitting(): ClientSession {
        val session = connect()
        client.clientSends("/quit\r")
        session.processInput()
        session.sendOutput()
        assertEquals(0, client.quitStatus, "quitting")
        client.takeSentText()
        return session
    }

    @Test
    fun `what the client sent reaches the chat`() {
        val session = connect()
        client.clientSends("hello\r")
        session.processInput()
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `what the client sent before its end of input still counts and the end is a quit`() {
        val session = connect()
        client.clientSends("hello\r")
        client.clientEndsInput()
        session.processInput()
        session.sendOutput()
        assertEquals(listOf("hello"), bobHeard())
        assertEquals(0, client.quitStatus)
    }

    @Test
    fun `the chat's output is sent`() {
        val session = connect()
        session.deliverEvents()
        session.sendOutput()
        assertTrue("Welcome" in client.takeSentText())
    }

    @Test
    fun `a client that leaves too much output unread is dropped for not reading`() {
        val session = connect()
        client.overflow = ClientOverflow.OUTPUT
        session.sendOutput()
        assertEquals(DropReason.NOT_READING, session.dropReason)
        assertTrue(session.shouldClose)
    }

    @Test
    fun `input over the limit drops the client and tells it why once`() {
        val session = connect()
        client.overflow = ClientOverflow.INPUT
        client.clientSends("lost\r")
        session.processInput()
        session.processInput()
        assertEquals(DropReason.INPUT_OVERFLOW, session.dropReason)
        assertEquals(emptyList(), bobHeard(), "nothing after the overflow reaches the chat")
        session.close()
        val sent = client.takeSentText()
        assertEquals(1, sent.split(INPUT_OVERFLOW_NOTICE).size - 1, sent)
    }

    @Test
    fun `a quit tells the client its exit status and ends when the client has ended`() {
        val session = quitting()
        session.refresh()
        assertFalse(session.shouldClose, "while the client closes")
        client.hasEnded = true
        session.refresh()
        assertTrue(session.shouldClose)
        assertNull(session.dropReason)
    }

    @Test
    fun `a client that has ended closes the session and the person leaves`() {
        val session = connect()
        bob.takeEvents()
        client.hasEnded = true
        session.refresh()
        assertTrue(session.shouldClose)
        assertNull(session.dropReason)
        assertTrue(bob.takeEvents().any { it is ChatEvent.Left })
    }

    @Test
    fun `closing closes the client`() {
        val session = connect()
        session.close()
        assertTrue(client.isClosed)
        assertNull(client.closeStatus)
        assertTrue(session.isClosed)
    }

    @Test
    fun `nothing more is sent during a quit`() {
        val session = quitting()
        chat.say(bob, "hi")
        session.deliverEvents()
        session.sendOutput()
        assertEquals("", client.takeSentText())
    }

    @Test
    fun `no events are delivered during a quit`() {
        val session = quitting()
        chat.say(bob, "hi")
        session.deliverEvents()
        session.close()
        assertEquals("", client.takeSentText(), "nothing delivered")
    }

    @Test
    fun `a client that has ended does not begin a quit`() {
        val session = connect()
        client.clientSends("/quit\r")
        session.processInput()
        client.hasEnded = true
        session.sendOutput()
        assertNull(client.quitStatus)
        assertTrue(session.shouldClose)
    }

    @Test
    fun `input that is still waiting after closing is ignored`() {
        val session = connect()
        client.clientSends("hello\r")
        session.close()
        session.processInput()
        assertEquals(emptyList(), bobHeard())
    }

    @Test
    fun `a later drop reason replaces an earlier one`() {
        val session = connect()
        client.overflow = ClientOverflow.INPUT
        session.processInput()
        assertEquals(DropReason.INPUT_OVERFLOW, session.dropReason)
        client.overflow = ClientOverflow.OUTPUT
        session.sendOutput()
        assertEquals(DropReason.NOT_READING, session.dropReason)
    }

    @Test
    fun `a client that ends keeps the drop reason`() {
        val session = connect()
        client.overflow = ClientOverflow.INPUT
        session.processInput()
        client.hasEnded = true
        session.refresh()
        assertTrue(session.shouldClose)
        assertEquals(DropReason.INPUT_OVERFLOW, session.dropReason)
    }

    @Test
    fun `a closed session still counts as one to close`() {
        val session = connect()
        session.close()
        assertTrue(session.shouldClose, "or the loop would serve it on a freed client")
    }

    @Test
    fun `a shutdown tells the person and closes the client`() {
        val session = connect()
        session.shutDown()
        assertTrue("server shutting down" in client.takeSentText())
        assertTrue(client.isClosed)
    }

    @Test
    fun `a new login elsewhere tells the person and closes the client`() {
        val session = connect()
        session.closeForNewLogin()
        assertTrue(LOGGED_IN_ELSEWHERE_NOTICE in client.takeSentText())
        assertTrue(client.isClosed)
    }

    @Test
    fun `a new login elsewhere keeps the user in the chat`() {
        val session = connect()
        session.user.takeEvents()
        session.closeForNewLogin()
        assertTrue(bob.takeEvents().none { it is ChatEvent.Left }, "bob saw alice leave")
        chat.say(bob, "still there?")
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(bob.profile, "still there?")), session.user.takeEvents())
    }
}
