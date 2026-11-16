package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.chat.RoomId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The room's one rule: who gets which event. */
class RoomTest {
    private val room = Room(RoomId.Main)

    private fun user(nick: String) = User("SHA256:$nick", Profile(nick, NickColor.RED), joinId = "$nick#1", onEvents = {})

    private fun added(nick: String) = user(nick).also { room.add(it); it.takeEvents() }

    @Test
    fun `a newcomer is announced to everyone else`() {
        val alice = added("alice")
        val bob = user("bob")
        room.add(bob)
        assertTrue(bob.takeEvents().isEmpty())
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(bob.profile, bob.fingerprint)), alice.takeEvents())
    }

    @Test
    fun `a message goes to everyone but its sender`() {
        val alice = added("alice")
        val bob = added("bob")
        alice.takeEvents()
        room.say(alice, "hi")
        assertTrue(alice.takeEvents().isEmpty())
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(alice.profile, "hi")), bob.takeEvents())
    }

    @Test
    fun `an announcement goes to everyone`() {
        val alice = added("alice")
        val bob = added("bob")
        alice.takeEvents()
        val event = ChatEvent.Renamed("alice", alice.fingerprint, alice.profile)
        room.announce(event)
        assertEquals(listOf<ChatEvent>(event), alice.takeEvents())
        assertEquals(listOf<ChatEvent>(event), bob.takeEvents())
    }

    @Test
    fun `a departure is announced once`() {
        val alice = added("alice")
        val bob = added("bob")
        room.remove(alice)
        room.remove(alice)
        assertEquals(1, bob.takeEvents().count { it is ChatEvent.Left })
    }

    @Test
    fun `a message is remembered with the profile its sender had then`() {
        val alice = added("alice")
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
        val alice = added("alice")
        repeat(ROOM_HISTORY_MESSAGES + 5) { room.say(alice, "m$it") }
        assertEquals(ROOM_HISTORY_MESSAGES, room.history.size)
        assertEquals("m5", room.history.first().text)
        assertEquals("m${ROOM_HISTORY_MESSAGES + 4}", room.history.last().text)
    }

    @Test
    fun `a message that skips the room's members still counts in its history`() {
        val alice = user("alice")
        room.say(alice, "alone")
        assertEquals(listOf("alone"), room.history.map { it.text })
    }
}
