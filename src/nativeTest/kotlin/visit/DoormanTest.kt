package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.FakeClient
import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.RecordingChat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.ALREADY_LOGGED_IN_NOTICE
import io.github.dandidev.sshc.NICK_NOT_ALLOWED_NOTICE
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** Who comes in: a name that is no nick is turned away at the door, anyone else is checked in by the reception. */
class DoormanTest {
    private val chat = RecordingChat()
    private val ssh = FakeSshServer()
    private val doorman = Doorman(ssh, Reception(ssh, chat, FloodGuard(clock = { Duration.ZERO }), pickColor = { NickColor.CYAN }))

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    private fun admit(client: FakeClient) = doorman.admit(client.loggedInClient)

    @Test
    fun `a client whose name is a nick is checked in under its presence and welcomed`() {
        val client = ssh.client("alice")
        admit(client)
        assertEquals(listOf(client.id.presence()), chat.applied.filterIsInstance<ChatCommand.Join>().map { it.presence })
        assertTrue("Welcome, " in client.takeSentText())
        assertEquals(false, client.isClosed)
    }

    @Test
    fun `a person who came in is logged`() {
        admit(ssh.client("alice", clientAddress = "203.0.113.7:50001"))
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' join accepted"), takeLogged())
    }

    @Test
    fun `a join is given to the chat with the picked color`() {
        admit(ssh.client("alice"))
        assertEquals(listOf(NickColor.CYAN), chat.applied.filterIsInstance<ChatCommand.Join>().map { it.color })
    }

    @Test
    fun `a name that is no nick is refused without asking the chat and told why and closed with exit status 1 and logged`() {
        val hostile = ssh.client("ali\u0007ce", clientAddress = "203.0.113.9:50001")
        admit(hostile)
        assertTrue(chat.applied.isEmpty(), "the chat was asked")
        // The notice is wider than the terminal, so it is wrapped where it had a space.
        assertTrue(NICK_NOT_ALLOWED_NOTICE in hostile.takeSentText().replace("\r\n", " "))
        assertEquals(1, hostile.closeStatus)
        assertEquals(
            listOf("INFO 203.0.113.9:50001 SHA256:alice - join refused, username 'ali\\x07ce': nick not allowed"),
            takeLogged(),
        )
    }

    @Test
    fun `a nick that is taken is told with that nick and closed with exit status 1`() {
        admit(ssh.client("alice"))
        val second = ssh.client("ALICE")
        admit(second)
        assertTrue("* name 'ALICE' is taken, please connect with another one" in second.takeSentText())
        assertEquals(1, second.closeStatus)
    }

    @Test
    fun `a key that is in the chat already is told and closed and the old client is left alone`() {
        val old = ssh.client("alice")
        admit(old)
        val again = ssh.client("alice")
        admit(again)
        assertTrue(ALREADY_LOGGED_IN_NOTICE in again.takeSentText())
        assertEquals(1, again.closeStatus)
        assertEquals(false, old.isClosed)
    }

    @Test
    fun `a client the chat refuses gets no visit and what it sends is ignored`() {
        val reception = Reception(ssh, chat, FloodGuard(clock = { Duration.ZERO }))
        val doorman = Doorman(ssh, reception)
        doorman.admit(ssh.client("bob").loggedInClient)
        val again = ssh.client("bob")
        doorman.admit(again.loggedInClient)
        reception.handle(again.sends("hello\r"))
        assertTrue(chat.applied.none { it is ChatCommand.Say })
    }
}
