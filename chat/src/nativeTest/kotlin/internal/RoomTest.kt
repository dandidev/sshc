package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.chat.Profile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val HISTORY_MESSAGES = 5

/** The room's one rule: who gets which event, and what it keeps to show to whoever joins. */
class RoomTest {
    private val room = Room(historyMessages = HISTORY_MESSAGES)

    private val outbox = Outbox()
    private val shown = mutableMapOf<Presence, MutableList<ChatEvent>>()

    private fun user(nick: String) = User(presence(nick), fingerprint(nick), Profile(nick, NickColor.RED), outbox)

    // What the room has posted for [user] since the last call.
    private fun User.takeEvents(): List<ChatEvent> {
        for ((key, events) in outbox.takeAll()) shown.getOrPut(key) { mutableListOf() } += events
        return shown.remove(presence).orEmpty()
    }

    private fun joined(nick: String) = user(nick).also { room.join(it); it.takeEvents() }

    @Test
    fun `a newcomer is announced to everyone else`() {
        val alice = joined("alice")
        val bob = user("bob")
        room.join(bob)
        assertTrue(bob.takeEvents().isEmpty())
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(bob.profile, bob.fingerprint)), alice.takeEvents())
    }

    @Test
    fun `a message goes to everyone but its sender`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        room.say(alice, "hi")
        assertTrue(alice.takeEvents().isEmpty())
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(alice.profile, "hi")), bob.takeEvents())
    }

    @Test
    fun `an announcement goes to everyone`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        val event = ChatEvent.NickChanged("alice", alice.fingerprint, alice.profile)
        room.announce(event)
        assertEquals(listOf<ChatEvent>(event), alice.takeEvents())
        assertEquals(listOf<ChatEvent>(event), bob.takeEvents())
    }

    @Test
    fun `a departure is announced once`() {
        val alice = joined("alice")
        val bob = joined("bob")
        room.leave(alice)
        room.leave(alice)
        assertEquals(1, bob.takeEvents().count { it is ChatEvent.Left })
    }

    @Test
    fun `a message is remembered with the profile its sender had then`() {
        val alice = joined("alice")
        room.say(alice, "one")
        alice.profile = alice.profile.copy(nick = "carol")
        room.say(alice, "two")
        assertEquals(
            listOf(ChatEvent.Said(Profile("alice", NickColor.RED), "one"), ChatEvent.Said(Profile("carol", NickColor.RED), "two")),
            room.history,
        )
    }

    @Test
    fun `the room keeps only its last messages`() {
        val alice = joined("alice")
        repeat(HISTORY_MESSAGES + 5) { room.say(alice, "m$it") }
        assertEquals(HISTORY_MESSAGES, room.history.size)
        assertEquals("m5", room.history.first().text)
        assertEquals("m${HISTORY_MESSAGES + 4}", room.history.last().text)
    }

    @Test
    fun `a message that skips the room's users still counts in its history`() {
        val alice = user("alice")
        room.say(alice, "alone")
        assertEquals(listOf("alone"), room.history.map { it.text })
    }

    @Test
    fun `a newcomer is shown the last messages as they were said and nobody else is`() {
        val alice = joined("alice")
        room.say(alice, "one")
        room.say(alice, "two")
        val bob = user("bob")
        room.join(bob)
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(alice.profile, "one"), ChatEvent.Said(alice.profile, "two")), bob.takeEvents())
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(bob.profile, bob.fingerprint)), alice.takeEvents())
    }

    @Test
    fun `a newcomer to a room with no messages is shown nothing`() {
        val alice = user("alice")
        room.join(alice)
        assertTrue(alice.takeEvents().isEmpty())
    }

    @Test
    fun `a newcomer is shown only as many messages as the room keeps`() {
        val alice = joined("alice")
        repeat(HISTORY_MESSAGES + 3) { room.say(alice, "m$it") }
        val bob = user("bob")
        room.join(bob)
        assertEquals((3..<HISTORY_MESSAGES + 3).map { "m$it" }, bob.takeEvents().filterIsInstance<ChatEvent.Said>().map { it.text })
    }

    @Test
    fun `a message is shown with the nick its sender had when it was said`() {
        val alice = joined("alice")
        room.say(alice, "before")
        alice.profile = alice.profile.copy(nick = "carol")
        val bob = user("bob")
        room.join(bob)
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(Profile("alice", NickColor.RED), "before")), bob.takeEvents())
    }
}
