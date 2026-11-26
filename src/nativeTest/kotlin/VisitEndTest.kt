package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.ChatApi
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.ssh.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** How a visit ends, and why: the program's decisions over a fake client and a real chat. */
class VisitEndTest {
    private val ssh = fakeSshServer().also { freshChat() }
    private val proposed = mutableListOf<ChatCommand>()
    private val commandLog = object : CommandLog {
        override fun propose(command: ChatCommand): CommandOutcome {
            proposed += command
            return ChatApi.apply(command)
        }
    }
    private val client = ssh.client("alice")

    // Another person in the chat, to see what reaches it.
    private val bob = join("bob").also { takeChatEvents(it) }

    // Returns the fingerprint of the person who came in.
    private fun join(username: String): String {
        commandLog.propose(ChatCommand.Join("SHA256:$username", username, NickColor.RED))
        return "SHA256:$username"
    }

    private fun say(fingerprint: String, text: String) = commandLog.propose(ChatCommand.Say(fingerprint, text))

    private fun connect() =
        Visit(client.id, client.clientAddress, join("alice"), commandLog, FloodGuard(clock = { Duration.ZERO }), pickColor = { NickColor.RED })

    // The messages bob was shown since the last call.
    private fun bobHeard(): List<String> = takeChatEvents(bob).filterIsInstance<ChatEvent.Said>().map { it.text }

    // A visit whose person has quit: the client was told, and is to close the connection.
    private fun quitting(): Visit {
        val visit = connect()
        visit.receive(client.sends("/quit\r"))
        assertEquals(0, client.quitStatus, "quitting")
        client.takeSentText()
        return visit
    }

    @Test
    fun `what the client sent reaches the chat`() {
        val visit = connect()
        visit.receive(client.sends("hello\r"))
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `what the client sent before its end of input still counts and the end is a quit`() {
        val visit = connect()
        visit.receive(client.sends("hello\r", isEndOfInput = true))
        assertEquals(listOf("hello"), bobHeard())
        assertEquals(0, client.quitStatus)
    }

    @Test
    fun `the chat's output is sent`() {
        val visit = connect()
        visit.showEvents()
        assertTrue("Welcome" in client.takeSentText())
    }

    @Test
    fun `a client that leaves too much output unread is dropped for not reading`() {
        val visit = connect()
        visit.handleOverflow(Buffer.OUTPUT)
        assertEquals(LeaveReason.Dropped(DropReason.NOT_READING), visit.leaveReason)
        assertTrue(visit.shouldClose)
    }

    @Test
    fun `input over the limit drops the client and tells it why once`() {
        val visit = connect()
        visit.handleOverflow(Buffer.INPUT)
        visit.receive(client.sends("lost\r"))
        visit.receive(client.sends("lost too\r"))
        assertEquals(LeaveReason.Dropped(DropReason.INPUT_OVERFLOW), visit.leaveReason)
        assertEquals(emptyList(), bobHeard(), "nothing after the overflow reaches the chat")
        visit.close()
        val sent = client.takeSentText()
        assertEquals(1, sent.split(INPUT_OVERFLOW_NOTICE).size - 1, sent)
    }

    @Test
    fun `a quit tells the client its exit status and ends when the client has ended`() {
        val visit = quitting()
        assertFalse(visit.shouldClose, "while the client closes")
        assertEquals(LeaveReason.Quit, visit.leaveReason, "decided at once")
        visit.endConnection(error = null)
        assertTrue(visit.shouldClose)
        assertEquals(LeaveReason.Quit, visit.leaveReason)
    }

    @Test
    fun `a client that has ended closes the visit and is a lost connection`() {
        val visit = connect()
        visit.endConnection("Socket error: disconnected")
        assertTrue(visit.shouldClose)
        assertEquals(LeaveReason.Lost("Socket error: disconnected"), visit.leaveReason)
    }

    @Test
    fun `a lost connection that libssh did not explain has no explanation`() {
        val visit = connect()
        visit.endConnection(error = null)
        assertEquals(LeaveReason.Lost(null), visit.leaveReason)
    }

    @Test
    fun `a visit still going has no leave reason`() {
        val visit = connect()
        visit.showEvents()
        assertNull(visit.leaveReason)
    }

    @Test
    fun `a quit is a quit and not a lost connection even when the client then ends`() {
        val visit = quitting()
        visit.endConnection("Socket error: disconnected")
        assertEquals(LeaveReason.Quit, visit.leaveReason)
    }

    @Test
    fun `the end of input is a quit`() {
        val visit = connect()
        visit.receive(client.endsInput())
        assertEquals(LeaveReason.Quit, visit.leaveReason)
    }

    @Test
    fun `a drop stays a drop when the client then ends`() {
        val visit = connect()
        visit.handleOverflow(Buffer.INPUT)
        visit.endConnection(error = null)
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
    fun `a quit whose connection then ends is over and stays a quit`() {
        val visit = connect()
        visit.receive(client.sends("/quit\r"))
        visit.endConnection("Socket error: disconnected")
        assertTrue(visit.shouldClose)
        assertEquals(LeaveReason.Quit, visit.leaveReason)
    }

    @Test
    fun `input that is still waiting after closing is ignored`() {
        val visit = connect()
        visit.close()
        visit.receive(client.sends("hello\r"))
        assertEquals(emptyList(), bobHeard())
    }

    @Test
    fun `a later drop reason replaces an earlier one`() {
        val visit = connect()
        visit.handleOverflow(Buffer.INPUT)
        assertEquals(LeaveReason.Dropped(DropReason.INPUT_OVERFLOW), visit.leaveReason)
        visit.handleOverflow(Buffer.OUTPUT)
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
