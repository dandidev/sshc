package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.ClientOverflow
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
        override fun propose(command: ChatCommand) {
            proposed += command
            chat.apply(command)
        }
    }
    private val client = FakeSshClient("alice")

    // Another person in the chat, to see what reaches it.
    private val bob = join("bob").also { it.takeEvents() }

    private fun join(username: String): User {
        commandLog.propose(ChatCommand.Join("SHA256:$username", username, "$username#1", NickColor.RED))
        return chat.userOrNull("SHA256:$username")!!
    }

    private fun say(user: User, text: String) = commandLog.propose(ChatCommand.Say(user.fingerprint, text))

    private fun connect() =
        Visit(client, join("alice"), "alice#1", commandLog, FloodGuard(clock = { Duration.ZERO }), floodKey = "alice", pickColor = { NickColor.RED })

    // The messages bob was shown since the last call.
    private fun bobHeard(): List<String> = bob.takeEvents().filterIsInstance<ChatEvent.Said>().map { it.text }

    // A visit whose person has quit: the client was told, and is to close the connection.
    private fun quitting(): Visit {
        val visit = connect()
        client.clientSends("/quit\r")
        visit.processInput()
        visit.sendOutput()
        assertEquals(0, client.quitStatus, "quitting")
        client.takeSentText()
        return visit
    }

    @Test
    fun `what the client sent reaches the chat`() {
        val visit = connect()
        client.clientSends("hello\r")
        visit.processInput()
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `what the client sent before its end of input still counts and the end is a quit`() {
        val visit = connect()
        client.clientSends("hello\r")
        client.clientEndsInput()
        visit.processInput()
        visit.sendOutput()
        assertEquals(listOf("hello"), bobHeard())
        assertEquals(0, client.quitStatus)
    }

    @Test
    fun `the chat's output is sent`() {
        val visit = connect()
        visit.deliverEvents()
        visit.sendOutput()
        assertTrue("Welcome" in client.takeSentText())
    }

    @Test
    fun `a client that leaves too much output unread is dropped for not reading`() {
        val visit = connect()
        client.overflow = ClientOverflow.OUTPUT
        visit.sendOutput()
        assertEquals(DropReason.NOT_READING, visit.dropReason)
        assertTrue(visit.shouldClose)
    }

    @Test
    fun `input over the limit drops the client and tells it why once`() {
        val visit = connect()
        client.overflow = ClientOverflow.INPUT
        client.clientSends("lost\r")
        visit.processInput()
        visit.processInput()
        assertEquals(DropReason.INPUT_OVERFLOW, visit.dropReason)
        assertEquals(emptyList(), bobHeard(), "nothing after the overflow reaches the chat")
        visit.close()
        val sent = client.takeSentText()
        assertEquals(1, sent.split(INPUT_OVERFLOW_NOTICE).size - 1, sent)
    }

    @Test
    fun `a quit tells the client its exit status and ends when the client has ended`() {
        val visit = quitting()
        visit.refresh()
        assertFalse(visit.shouldClose, "while the client closes")
        client.hasEnded = true
        visit.refresh()
        assertTrue(visit.shouldClose)
        assertNull(visit.dropReason)
    }

    @Test
    fun `a client that has ended closes the visit and the person stays for now`() {
        val visit = connect()
        bob.takeEvents()
        client.hasEnded = true
        visit.refresh()
        assertTrue(visit.shouldClose)
        assertNull(visit.dropReason)
        assertTrue(visit.isLost)
        assertTrue(bob.takeEvents().none { it is ChatEvent.Left }, "the others heard of a leave")
        assertTrue(proposed.none { it is ChatCommand.LeaveChat })
    }

    @Test
    fun `a visit still going is not lost`() {
        val visit = connect()
        visit.refresh()
        assertFalse(visit.isLost)
    }

    @Test
    fun `a quit leaves at once and is not a lost connection`() {
        val visit = quitting()
        bob.takeEvents()
        client.hasEnded = true
        visit.refresh()
        assertFalse(visit.isLost)
        assertTrue(bob.takeEvents().any { it is ChatEvent.Left })
    }

    @Test
    fun `a drop leaves at once and is not a lost connection`() {
        val visit = connect()
        client.overflow = ClientOverflow.INPUT
        visit.processInput()
        bob.takeEvents()
        client.hasEnded = true
        visit.refresh()
        assertFalse(visit.isLost)
        assertTrue(bob.takeEvents().any { it is ChatEvent.Left })
    }

    @Test
    fun `the leave of a quit is proposed once with the visit's own join id however many rounds follow`() {
        val visit = quitting()
        client.hasEnded = true
        repeat(3) { visit.refresh() }
        assertEquals(listOf(ChatCommand.LeaveChat("SHA256:alice", "alice#1")), proposed.filterIsInstance<ChatCommand.LeaveChat>())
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
        visit.deliverEvents()
        visit.sendOutput()
        assertEquals("", client.takeSentText())
    }

    @Test
    fun `no events are delivered during a quit`() {
        val visit = quitting()
        say(bob, "hi")
        visit.deliverEvents()
        visit.close()
        assertEquals("", client.takeSentText(), "nothing delivered")
    }

    @Test
    fun `a client that has ended does not begin a quit`() {
        val visit = connect()
        client.clientSends("/quit\r")
        visit.processInput()
        client.hasEnded = true
        visit.sendOutput()
        assertNull(client.quitStatus)
        assertTrue(visit.shouldClose)
    }

    @Test
    fun `input that is still waiting after closing is ignored`() {
        val visit = connect()
        client.clientSends("hello\r")
        visit.close()
        visit.processInput()
        assertEquals(emptyList(), bobHeard())
    }

    @Test
    fun `a later drop reason replaces an earlier one`() {
        val visit = connect()
        client.overflow = ClientOverflow.INPUT
        visit.processInput()
        assertEquals(DropReason.INPUT_OVERFLOW, visit.dropReason)
        client.overflow = ClientOverflow.OUTPUT
        visit.sendOutput()
        assertEquals(DropReason.NOT_READING, visit.dropReason)
    }

    @Test
    fun `a client that ends keeps the drop reason`() {
        val visit = connect()
        client.overflow = ClientOverflow.INPUT
        visit.processInput()
        client.hasEnded = true
        visit.refresh()
        assertTrue(visit.shouldClose)
        assertEquals(DropReason.INPUT_OVERFLOW, visit.dropReason)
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

    @Test
    fun `a new login elsewhere tells the person and closes the client`() {
        val visit = connect()
        visit.closeForNewLogin()
        assertTrue(LOGGED_IN_ELSEWHERE_NOTICE in client.takeSentText())
        assertTrue(client.isClosed)
    }

    @Test
    fun `a new login elsewhere keeps the user in the chat`() {
        val visit = connect()
        visit.user.takeEvents()
        visit.closeForNewLogin()
        assertTrue(bob.takeEvents().none { it is ChatEvent.Left }, "bob saw alice leave")
        say(bob, "still there?")
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(bob.profile, "still there?")), visit.user.takeEvents())
    }
}
