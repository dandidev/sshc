package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatSession
import io.github.dandidev.sshc.ssh.ClientOverflow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// A message from alice as the chat shows it: her colored nick, then the text up to the end of its line.
private val ALICE_SAID = Regex("alice\u001b\\[0m: ([^\r\u001b]*)")

/** One connection between a fake client and a real chat: the program's decisions, without SSH or sockets. */
class ConnectionTest {
    private val chat = Chat()
    private val client = FakeSshClient()

    // Another user in the chat, to see what reaches it.
    private val bobScreen = StringBuilder()
    private val bob = chat.newSession("SHA256:bob", "bob", { bobScreen.append(it) }, onEvents = {}, tryTakeMessage = { true })
        .also { it.join(); it.deliver(); bobScreen.clear() }

    // The chat session of the connection under test.
    private lateinit var alice: ChatSession

    private fun connect(): Connection {
        lateinit var connection: Connection
        alice = chat.newSession(
            "SHA256:alice", "alice", { connection.enqueueOutput(it) },
            onEvents = {}, tryTakeMessage = { true },
        )
        connection = Connection(client, alice)
        connection.joinChat()
        return connection
    }

    // What bob was shown since the last call.
    private fun bobSees(): String {
        bob.deliver()
        return bobScreen.toString().also { bobScreen.clear() }
    }

    // The messages from alice that bob was shown since the last call.
    private fun bobHeard(): List<String> = ALICE_SAID.findAll(bobSees()).map { it.groupValues[1] }.toList()

    // A connection whose user has quit: the client was told, and is to close the connection.
    private fun quitting(): Connection {
        val connection = connect()
        client.clientSends("/quit\r")
        connection.processInput()
        connection.sendOutput()
        assertEquals(0, client.quitStatus, "quitting")
        client.takeSentText()
        return connection
    }

    @Test
    fun `what the client sent reaches the chat`() {
        val connection = connect()
        client.clientSends("hello\r")
        connection.processInput()
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `what the client sent before its end of input still counts and the end is a quit`() {
        val connection = connect()
        client.clientSends("hello\r")
        client.clientEndsInput()
        connection.processInput()
        connection.sendOutput()
        assertEquals(listOf("hello"), bobHeard())
        assertEquals(0, client.quitStatus)
    }

    @Test
    fun `the chat's output is sent`() {
        val connection = connect()
        connection.deliverEvents()
        connection.sendOutput()
        assertTrue("Welcome" in client.takeSentText())
    }

    @Test
    fun `a client that leaves too much output unread is dropped for not reading`() {
        val connection = connect()
        client.overflow = ClientOverflow.OUTPUT
        connection.sendOutput()
        assertEquals(DropReason.NOT_READING, connection.dropReason)
        assertTrue(connection.shouldClose)
    }

    @Test
    fun `input over the limit drops the client and tells it why once`() {
        val connection = connect()
        client.overflow = ClientOverflow.INPUT
        client.clientSends("lost\r")
        connection.processInput()
        connection.processInput()
        assertEquals(DropReason.INPUT_OVERFLOW, connection.dropReason)
        assertEquals(emptyList(), bobHeard(), "nothing after the overflow reaches the chat")
        connection.close()
        val sent = client.takeSentText()
        assertEquals(1, sent.split(DropReason.INPUT_OVERFLOW.userMessage!!).size - 1, sent)
    }

    @Test
    fun `a quit tells the client its exit status and ends when the client has ended`() {
        val connection = quitting()
        connection.refresh()
        assertFalse(connection.shouldClose, "while the client closes")
        client.hasEnded = true
        connection.refresh()
        assertTrue(connection.shouldClose)
        assertNull(connection.dropReason)
    }

    @Test
    fun `a client that has ended closes the connection and the user leaves`() {
        val connection = connect()
        bobSees()
        client.hasEnded = true
        connection.refresh()
        assertTrue(connection.shouldClose)
        assertNull(connection.dropReason)
        assertTrue(bobSees().contains(Regex("alice.* left")))
    }

    @Test
    fun `closing closes the client`() {
        val connection = connect()
        connection.close()
        assertTrue(client.isClosed)
        assertNull(client.closeStatus)
        assertTrue(connection.isClosed)
    }

    @Test
    fun `nothing more is sent during a quit`() {
        val connection = quitting()
        connection.enqueueOutput("late")
        connection.sendOutput()
        assertEquals("", client.takeSentText())
    }

    @Test
    fun `no events are delivered during a quit`() {
        val connection = quitting()
        bob.receive("hi\r".encodeToByteArray())
        connection.deliverEvents()
        connection.close()
        assertEquals("", client.takeSentText(), "nothing delivered")
    }

    @Test
    fun `a client that has ended does not begin a quit`() {
        val connection = connect()
        client.clientSends("/quit\r")
        connection.processInput()
        client.hasEnded = true
        connection.sendOutput()
        assertNull(client.quitStatus)
        assertTrue(connection.shouldClose)
    }

    @Test
    fun `input that is still waiting after closing is ignored`() {
        val connection = connect()
        client.clientSends("hello\r")
        connection.close()
        connection.processInput()
        assertEquals(emptyList(), bobHeard())
    }

    @Test
    fun `a later drop reason replaces an earlier one`() {
        val connection = connect()
        client.overflow = ClientOverflow.INPUT
        connection.processInput()
        assertEquals(DropReason.INPUT_OVERFLOW, connection.dropReason)
        client.overflow = ClientOverflow.OUTPUT
        connection.sendOutput()
        assertEquals(DropReason.NOT_READING, connection.dropReason)
    }

    @Test
    fun `a client that ends keeps the drop reason`() {
        val connection = connect()
        client.overflow = ClientOverflow.INPUT
        connection.processInput()
        client.hasEnded = true
        connection.refresh()
        assertTrue(connection.shouldClose)
        assertEquals(DropReason.INPUT_OVERFLOW, connection.dropReason)
    }

    @Test
    fun `a closed connection still counts as one to close`() {
        val connection = connect()
        connection.close()
        assertTrue(connection.shouldClose, "or the reactor would serve it on a freed client")
    }
}
