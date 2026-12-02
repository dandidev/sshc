package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.text.Text
import io.github.dandidev.sshc.RecordingChat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.presence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The events of the chat, taken for one person while the others' wait. */
class ChatEventsTest {
    private val chat = RecordingChat()
    private val events = ChatEvents(chat)

    private fun join(name: String) = chat.apply(ChatCommand.Join(presence(name), fingerprint(name), Text.of(name), NickColor.RED))

    @Test
    fun `one person's events are taken and the others' are kept`() {
        join("alice")
        join("bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.Welcome(chatProfile("bob"))), events.takeFor(presence("bob")))
        assertEquals(setOf(presence("alice")), events.takeAll().keys)
    }

    @Test
    fun `what is taken is not given again`() {
        join("alice")
        events.takeFor(presence("alice"))
        assertTrue(events.takeFor(presence("alice")).isEmpty())
        assertTrue(events.takeAll().isEmpty())
    }

    @Test
    fun `the kept events come with the new ones in order`() {
        join("alice")
        join("bob")
        events.takeFor(presence("bob"))
        chat.apply(ChatCommand.Say(presence("bob"), "hi"))
        val all = events.takeAll()
        assertEquals(listOf(presence("alice")), all.keys.toList())
        assertEquals(listOf("Welcome", "Joined"), all.getValue(presence("alice")).map { it::class.simpleName }.take(2))
        assertEquals(3, all.getValue(presence("alice")).size, "the welcome, bob's join and bob's message")
    }

    private fun chatProfile(name: String) = Profile(name, NickColor.RED)
}
