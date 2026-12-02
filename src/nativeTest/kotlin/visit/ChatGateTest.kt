package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.RecordingChat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.presence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The one way to the chat: a seat for each person, through which they send and take only what is theirs. */
class ChatGateTest {
    private val chat = RecordingChat()
    private val gate = ChatGate(chat)

    private fun join(name: String): ChatSeat =
        gate.seatFor(presence(name)).also { seat -> seat.send { ChatCommand.Join(it, fingerprint(name), nick(name), NickColor.RED) } }

    @Test
    fun `a seat sends under its own presence`() {
        val alice = join("alice")
        alice.send(ChatCommand::LeaveChat)
        assertEquals(ChatCommand.LeaveChat(presence("alice")), chat.applied.last())
        assertEquals(presence("alice"), alice.presence)
    }

    @Test
    fun `a seat takes only its own answers and the others' are kept for the round`() {
        join("alice")
        val bob = join("bob")
        assertIs<ChatEvent.Welcome>(bob.takeAnswers().single())
        assertEquals(setOf(presence("alice")), gate.takeAll().keys)
    }

    @Test
    fun `what is taken is not given again`() {
        val alice = join("alice")
        alice.takeAnswers()
        assertTrue(alice.takeAnswers().isEmpty())
        assertTrue(gate.takeAll().isEmpty())
    }

    @Test
    fun `the kept events come with the new ones in order`() {
        join("alice")
        val bob = join("bob")
        bob.takeAnswers()
        bob.send { ChatCommand.Say(it, "hi") }
        val alices = gate.takeAll().getValue(presence("alice"))
        assertEquals(listOf("Welcome", "Joined", "Said"), alices.map { it::class.simpleName })
    }
}
