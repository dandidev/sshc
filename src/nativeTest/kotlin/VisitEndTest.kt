package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** How a visit ends, and why: the program's decisions over a fake client and a real chat. */
class VisitEndTest {
    private val chat = Chat(onEvents = {})
    private val proposed = mutableListOf<ChatCommand>()
    private val commandLog = object : CommandLog {
        override fun propose(command: ChatCommand): Admission? {
            proposed += command
            return chat.apply(command)
        }
    }
    private val client = FakeClientConnection("alice")

    // Another person in the chat, to see what reaches it.
    private val bob = join("bob").also { it.takeEvents() }

    private fun join(username: String): User {
        commandLog.propose(ChatCommand.Join("SHA256:$username", username, NickColor.RED))
        return chat.userOrNull("SHA256:$username")!!
    }

    private fun say(user: User, text: String) = commandLog.propose(ChatCommand.Say(user.fingerprint, text))

    private fun connect() =
        Visit(client, join("alice"), commandLog, FloodGuard(clock = { Duration.ZERO }), pickColor = { NickColor.RED }) { _, _, _ -> }

    // The messages bob was shown since the last call.
    private fun bobHeard(): List<String> = bob.takeEvents().filterIsInstance<ChatEvent.Said>().map { it.text }

    // A visit whose person has quit: the client was told, and is to close the connection.
    private fun quitting(): Visit {
        val visit = connect()
        client.clientSends("/quit\r")
        visit.processReceived()
        visit.flush()
        assertEquals(0, client.quitStatus, "quitting")
        client.takeSentText()
        return visit
    }

    @Test
    fun `what the client sent reaches the chat`() {
        val visit = connect()
        client.clientSends("hello\r")
        visit.processReceived()
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `what the client sent before its end of input still counts and the end is a quit`() {
        val visit = connect()
        client.clientSends("hello\r")
        client.clientEndsInput()
        visit.processReceived()
        visit.flush()
        assertEquals(listOf("hello"), bobHeard())
        assertEquals(0, client.quitStatus)
    }

    @Test
    fun `the chat's output is sent`() {
        val visit = connect()
        visit.showEvents()
        visit.flush()
        assertTrue("Welcome" in client.takeSentText())
    }

    @Test
    fun `a client that leaves too much output unread is dropped for not reading`() {
        val visit = connect()
        client.overflowedBuffer = Buffer.OUTPUT
        visit.flush()
        assertEquals(LeaveReason.Dropped(DropReason.NOT_READING), visit.leaveReason)
        assertTrue(visit.shouldClose)
    }

    @Test
    fun `input over the limit drops the client and tells it why once`() {
        val visit = connect()
        client.overflowedBuffer = Buffer.INPUT
        client.clientSends("lost\r")
        visit.processReceived()
        visit.processReceived()
        assertEquals(LeaveReason.Dropped(DropReason.INPUT_OVERFLOW), visit.leaveReason)
        assertEquals(emptyList(), bobHeard(), "nothing after the overflow reaches the chat")
        visit.close()
        val sent = client.takeSentText()
        assertEquals(1, sent.split(INPUT_OVERFLOW_NOTICE).size - 1, sent)
    }

    @Test
    fun `a quit tells the client its exit status and ends when the client has ended`() {
        val visit = quitting()
        visit.endIfDisconnected()
        assertFalse(visit.shouldClose, "while the client closes")
        assertEquals(LeaveReason.Quit, visit.leaveReason, "decided at once")
        client.isDisconnected = true
        visit.endIfDisconnected()
        assertTrue(visit.shouldClose)
        assertEquals(LeaveReason.Quit, visit.leaveReason)
    }

    @Test
    fun `a client that has ended closes the visit and is a lost connection`() {
        val visit = connect()
        client.disconnectReason = "Socket error: disconnected"
        client.isDisconnected = true
        visit.endIfDisconnected()
        assertTrue(visit.shouldClose)
        assertEquals(LeaveReason.Lost("Socket error: disconnected"), visit.leaveReason)
    }

    @Test
    fun `a lost connection that libssh did not explain has no explanation`() {
        val visit = connect()
        client.isDisconnected = true
        visit.endIfDisconnected()
        assertEquals(LeaveReason.Lost(null), visit.leaveReason)
    }

    @Test
    fun `a visit still going has no leave reason`() {
        val visit = connect()
        visit.endIfDisconnected()
        assertNull(visit.leaveReason)
    }

    @Test
    fun `a quit is a quit and not a lost connection even when the client then ends`() {
        val visit = quitting()
        client.isDisconnected = true
        visit.endIfDisconnected()
        assertEquals(LeaveReason.Quit, visit.leaveReason)
    }

    @Test
    fun `the end of input is a quit`() {
        val visit = connect()
        client.clientEndsInput()
        visit.processReceived()
        assertEquals(LeaveReason.Quit, visit.leaveReason)
    }

    @Test
    fun `a drop stays a drop when the client then ends`() {
        val visit = connect()
        client.overflowedBuffer = Buffer.INPUT
        visit.processReceived()
        client.isDisconnected = true
        visit.endIfDisconnected()
        assertEquals(LeaveReason.Dropped(DropReason.INPUT_OVERFLOW), visit.leaveReason)
    }

    @Test
    fun `closing closes the client`() {
        val visit = connect()
        visit.close()
        assertTrue(client.isClosed)
        assertNull(client.closeStatus)
        assertTrue(visit.isClosed)
    }

    @Test
    fun `nothing more is sent during a quit`() {
        val visit = quitting()
        say(bob, "hi")
        visit.showEvents()
        visit.flush()
        assertEquals("", client.takeSentText())
    }

    @Test
    fun `no events are delivered during a quit`() {
        val visit = quitting()
        say(bob, "hi")
        visit.showEvents()
        visit.close()
        assertEquals("", client.takeSentText(), "nothing delivered")
    }

    @Test
    fun `a client that has ended does not begin a quit`() {
        val visit = connect()
        client.clientSends("/quit\r")
        visit.processReceived()
        client.isDisconnected = true
        visit.flush()
        assertNull(client.quitStatus)
        assertTrue(visit.shouldClose)
    }

    @Test
    fun `input that is still waiting after closing is ignored`() {
        val visit = connect()
        client.clientSends("hello\r")
        visit.close()
        visit.processReceived()
        assertEquals(emptyList(), bobHeard())
    }

    @Test
    fun `a later drop reason replaces an earlier one`() {
        val visit = connect()
        client.overflowedBuffer = Buffer.INPUT
        visit.processReceived()
        assertEquals(LeaveReason.Dropped(DropReason.INPUT_OVERFLOW), visit.leaveReason)
        client.overflowedBuffer = Buffer.OUTPUT
        visit.flush()
        assertEquals(LeaveReason.Dropped(DropReason.NOT_READING), visit.leaveReason)
    }

    @Test
    fun `a closed visit still counts as one to close`() {
        val visit = connect()
        visit.close()
        assertTrue(visit.shouldClose, "or the loop would serve it on a freed client")
    }

    @Test
    fun `a shutdown tells the person and closes the client`() {
        val visit = connect()
        visit.shutDown()
        assertTrue("server shutting down" in client.takeSentText())
        assertTrue(client.isClosed)
    }
}
