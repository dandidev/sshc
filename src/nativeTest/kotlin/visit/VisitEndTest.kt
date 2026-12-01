package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.ChatApi
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.commandlog.CommandLog
import io.github.dandidev.sshc.fakeSshServer
import io.github.dandidev.sshc.freshChat
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.receive
import io.github.dandidev.sshc.showEvents
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.takeChatEvents
import io.github.dandidev.sshc.username
import io.github.dandidev.sshc.view.INPUT_OVERFLOW_NOTICE
import io.github.dandidev.sshc.view.SHUTDOWN_NOTICE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** What ends a visit, and why: the program's decisions over a fake client and a real chat. */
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
    private fun join(username: String): Fingerprint {
        val fingerprint = Fingerprint("SHA256:$username")
        commandLog.propose(ChatCommand.Join(fingerprint, username, NickColor.RED))
        return fingerprint
    }

    private fun connect() = Visit(
        client.id, client.clientAddress, join("alice"), commandLog, FloodGuard(clock = { Duration.ZERO }),
        pickColor = { NickColor.RED },
    )

    // The messages bob was shown since the last call.
    private fun bobHeard(): List<String> = takeChatEvents(bob).filterIsInstance<ChatEvent.Said>().map { it.text }

    @Test
    fun `what the client sent reaches the chat and does not end the visit`() {
        val visit = connect()
        assertNull(visit.receive(client.sends("hello\r")))
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `what the client sent before its end of input still counts and the end is a quit`() {
        val visit = connect()
        assertEquals(LeaveReason.Quit, visit.receive(client.sends("hello\r", isEndOfInput = true)))
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `the chat's output is sent`() {
        val visit = connect()
        visit.showEvents()
        assertTrue("Welcome" in client.takeSentText())
    }

    @Test
    fun `a quit ends the visit and what comes after it in the same input is ignored`() {
        val visit = connect()
        assertEquals(LeaveReason.Quit, visit.receive(client.sends("/quit\rlate\r")))
        assertEquals(emptyList(), bobHeard())
    }

    @Test
    fun `the end of input is a quit`() {
        val visit = connect()
        assertEquals(LeaveReason.Quit, visit.receive(client.endsInput()))
    }

    @Test
    fun `a client that leaves too much output unread is dropped for not reading`() {
        val visit = connect()
        assertEquals(LeaveReason.Dropped(DropReason.NOT_READING), visit.handleOverflow(Buffer.OUTPUT))
    }

    @Test
    fun `input over the limit drops the client and tells it why`() {
        val visit = connect()
        assertEquals(LeaveReason.Dropped(DropReason.INPUT_OVERFLOW), visit.handleOverflow(Buffer.INPUT))
        val sent = client.takeSentText()
        assertEquals(1, sent.split(INPUT_OVERFLOW_NOTICE).size - 1, sent)
    }

    @Test
    fun `closing after a quit tells the client exit status 0`() {
        val visit = connect()
        visit.close(LeaveReason.Quit)
        assertTrue(client.isClosed)
        assertEquals(0, client.closeStatus)
    }

    @Test
    fun `closing a drop closes the client without an exit status`() {
        val visit = connect()
        visit.close(LeaveReason.Dropped(DropReason.NOT_READING))
        assertTrue(client.isClosed)
        assertNull(client.closeStatus)
    }

    @Test
    fun `a shutdown tells the person and closes the client`() {
        val visit = connect()
        visit.shutDown()
        assertTrue("server shutting down" in client.takeSentText())
        assertTrue(client.isClosed)
    }

    @Test
    fun `the shutdown notice starts on a line of its own`() {
        val visit = connect()
        client.takeSentText()
        visit.shutDown()
        assertEquals("\r\n$SHUTDOWN_NOTICE\r\n", client.takeSentText())
    }
}
