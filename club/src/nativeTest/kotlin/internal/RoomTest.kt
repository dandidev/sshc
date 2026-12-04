package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.Profile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val HISTORY_MESSAGES = 5

/** The room's one rule: who gets which event, and what it keeps to show to whoever joins. */
class RoomTest {
    private val room = Room(historyMessages = HISTORY_MESSAGES)

    private val outbox = Outbox()
    private val shown = mutableMapOf<Presence, MutableList<ClubEvent>>()

    private fun user(name: String) = User(presence(name), fingerprint(name), Profile(nick(name), NickColor.RED), outbox)

    // What the room has posted for [user] since the last call.
    private fun User.takeEvents(): List<ClubEvent> {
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
        assertEquals(listOf<ClubEvent>(ClubEvent.Joined(bob.profile, bob.fingerprint)), alice.takeEvents())
    }

    @Test
    fun `a message goes to everyone but its sender`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        room.say(alice, "hi")
        assertTrue(alice.takeEvents().isEmpty())
        assertEquals(listOf<ClubEvent>(ClubEvent.Said(alice.profile, "hi")), bob.takeEvents())
    }

    @Test
    fun `an announcement goes to everyone but the one it is about`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        val event = ClubEvent.NickChanged(nick("alice"), alice.fingerprint, alice.profile)
        room.announce(event, except = alice)
        assertTrue(alice.takeEvents().isEmpty())
        assertEquals(listOf<ClubEvent>(event), bob.takeEvents())
    }

    @Test
    fun `a departure is announced once`() {
        val alice = joined("alice")
        val bob = joined("bob")
        room.leave(alice)
        room.leave(alice)
        assertEquals(1, bob.takeEvents().count { it is ClubEvent.Left })
    }

    // What a newcomer called [name] is shown of the room as they join.
    private fun shownToNewcomer(name: String): List<ClubEvent> = user(name).also(room::join).takeEvents()

    @Test
    fun `a message is remembered with the profile its sender had then`() {
        val alice = joined("alice")
        room.say(alice, "one")
        alice.profile = alice.profile.copy(nick = nick("carol"))
        room.say(alice, "two")
        assertEquals(
            listOf(ClubEvent.Said(Profile(nick("alice"), NickColor.RED), "one"), ClubEvent.Said(Profile(nick("carol"), NickColor.RED), "two")),
            shownToNewcomer("bob"),
        )
    }

    @Test
    fun `the room keeps only its last messages`() {
        val alice = joined("alice")
        repeat(HISTORY_MESSAGES + 5) { room.say(alice, "m$it") }
        val texts = shownToNewcomer("bob").filterIsInstance<ClubEvent.Said>().map { it.text }
        assertEquals((5..<HISTORY_MESSAGES + 5).map { "m$it" }, texts)
    }

    @Test
    fun `a message that skips the room's users still counts in its history`() {
        val alice = user("alice")
        room.say(alice, "alone")
        assertEquals(listOf("alone"), shownToNewcomer("bob").filterIsInstance<ClubEvent.Said>().map { it.text })
    }

    @Test
    fun `a newcomer is shown the last messages as they were said and nobody else is`() {
        val alice = joined("alice")
        room.say(alice, "one")
        room.say(alice, "two")
        val bob = user("bob")
        room.join(bob)
        assertEquals(listOf<ClubEvent>(ClubEvent.Said(alice.profile, "one"), ClubEvent.Said(alice.profile, "two")), bob.takeEvents())
        assertEquals(listOf<ClubEvent>(ClubEvent.Joined(bob.profile, bob.fingerprint)), alice.takeEvents())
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
        assertEquals((3..<HISTORY_MESSAGES + 3).map { "m$it" }, bob.takeEvents().filterIsInstance<ClubEvent.Said>().map { it.text })
    }

    @Test
    fun `a message is shown with the nick its sender had when it was said`() {
        val alice = joined("alice")
        room.say(alice, "before")
        alice.profile = alice.profile.copy(nick = nick("carol"))
        val bob = user("bob")
        room.join(bob)
        assertEquals(listOf<ClubEvent>(ClubEvent.Said(Profile(nick("alice"), NickColor.RED), "before")), bob.takeEvents())
    }
}
