package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.FakeConnection
import io.github.dandidev.sshc.chat.User
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The rules of the chat room, and which events each member gets. */
class RoomTest {
    private val room = Room()

    private fun user(nick: String, fingerprint: String = "SHA256:$nick") =
        User(fingerprint, Profile(nick, NickColor.RED), room, FakeConnection(), tryTakeMessage = { true }, onEvents = {})

    private fun joined(nick: String) = user(nick).also { room.join(it); it.takeAll() }

    @Test
    fun `join welcomes the user and announces to others`() {
        val alice = joined("alice")
        val bob = user("bob")
        room.join(bob)
        assertEquals(listOf<ChatEvent>(ChatEvent.Welcome(bob.profile)), bob.takeAll())
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(bob.profile, bob.fingerprint)), alice.takeAll())
    }

    @Test
    fun `taken nick gets suffix on join`() {
        joined("bob")
        val second = user("BOB", "SHA256:other")
        room.join(second)
        assertEquals("BOB-2", second.profile.nick)
    }

    @Test
    fun `say skips the sender`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeAll()
        room.say(alice, "hi")
        assertTrue(alice.takeAll().isEmpty())
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(alice.profile, "hi")), bob.takeAll())
    }

    @Test
    fun `rename reaches everyone including the user`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeAll()
        room.changeNick(alice, "carol")
        val expected = listOf<ChatEvent>(ChatEvent.Renamed("alice", alice.fingerprint, Profile("carol", NickColor.RED)))
        assertEquals(expected, alice.takeAll())
        assertEquals(expected, bob.takeAll())
    }

    @Test
    fun `cannot take someone elses nick`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeAll()
        room.changeNick(alice, "BOB")
        assertEquals("alice", alice.profile.nick)
        assertEquals(listOf<ChatEvent>(ChatEvent.NickTaken("BOB")), alice.takeAll())
        assertTrue(bob.takeAll().isEmpty())
    }

    @Test
    fun `can change case of own nick`() {
        val alice = joined("alice")
        room.changeNick(alice, "Alice")
        assertEquals("Alice", alice.profile.nick)
    }

    @Test
    fun `same nick is no change`() {
        val alice = joined("alice")
        room.changeNick(alice, "alice")
        assertTrue(alice.takeAll().isEmpty())
    }

    @Test
    fun `changes color only for known names`() {
        val alice = joined("alice")
        room.changeColor(alice, "Green")
        assertEquals(NickColor.GREEN, alice.profile.color)
        assertEquals(listOf<ChatEvent>(ChatEvent.ColorSet("Green")), alice.takeAll())
        room.changeColor(alice, "nope")
        assertEquals(NickColor.GREEN, alice.profile.color)
        assertIs<ChatEvent.UnknownColor>(alice.takeAll().single())
    }

    @Test
    fun `leave is announced once and frees the nick`() {
        val alice = joined("alice")
        val bob = joined("bob")
        room.leave(alice)
        room.leave(alice)
        assertEquals(1, bob.takeAll().count { it is ChatEvent.Left })
        val again = user("alice", "SHA256:new")
        room.join(again)
        assertEquals("alice", again.profile.nick)
    }

    @Test
    fun `a user is signalled once until their events are taken`() {
        var signals = 0
        val alice = User(
            "SHA256:alice", Profile("alice", NickColor.RED), room, FakeConnection(),
            tryTakeMessage = { true }, onEvents = { signals++ },
        )
        room.join(alice)
        val bob = joined("bob")
        assertEquals(1, signals)
        alice.takeAll()
        room.say(bob, "one")
        room.say(bob, "two")
        assertEquals(2, signals)
    }

    @Test
    fun `busy room loses nothing`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeAll()
        repeat(100) { room.say(bob, "m$it") }
        val events = alice.takeAll()
        assertEquals(100, events.size)
        assertEquals(ChatEvent.Said(bob.profile, "m99"), events.last())
    }

    @Test
    fun `past event keeps the name it happened under`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeAll()
        room.say(alice, "before")
        room.changeNick(alice, "carol")
        assertEquals(ChatEvent.Said(Profile("alice", NickColor.RED), "before"), bob.takeAll().first())
    }
}
