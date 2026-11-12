package io.github.dandidev.sshc.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The chat as whoever runs it sees it: people let in, what they ask for, and the events each one gets. */
class ChatTest {
    private val signals = mutableMapOf<User, Int>()
    private val chat = Chat(onEvents = { signals[it] = (signals[it] ?: 0) + 1 })

    private fun join(username: String, fingerprint: String = "SHA256:$username"): User {
        val result = chat.join(fingerprint, username)
        assertIs<JoinResult.Joined>(result, username)
        return result.user
    }

    private fun joined(username: String) = join(username).also { it.takeEvents() }

    @Test
    fun `join welcomes the person and announces them to the others`() {
        val alice = joined("alice")
        val bob = join("bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.Welcome(bob.profile)), bob.takeEvents())
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(bob.profile, bob.fingerprint)), alice.takeEvents())
    }

    @Test
    fun `a name a terminal could act on is refused and nobody hears of it`() {
        val bob = joined("bob")
        assertEquals(JoinResult.NameRefused, chat.join("SHA256:evil", "ali\u0007ce"))
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `joining again with the same key gives the same user and only they are welcomed`() {
        val bob = joined("bob")
        val alice = joined("alice")
        bob.takeEvents()
        assertSame(alice, join("alice"))
        assertEquals(listOf<ChatEvent>(ChatEvent.Welcome(alice.profile)), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `joining again with the same key keeps the nick whatever the name`() {
        val alice = joined("alice")
        chat.changeNick(alice, "ally")
        assertEquals("ally", join("someone-else", alice.fingerprint).profile.nick)
    }

    @Test
    fun `joining again with the same key still refuses a name a terminal could act on`() {
        val alice = joined("alice")
        assertEquals(JoinResult.NameRefused, chat.join(alice.fingerprint, "ali\u0007ce"))
    }

    @Test
    fun `a user who joined again is still in the room`() {
        val alice = joined("alice")
        val bob = joined("bob")
        join("alice").takeEvents()
        chat.say(bob, "hi")
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(bob.profile, "hi")), alice.takeEvents())
    }

    @Test
    fun `the nick is the name tidied`() {
        assertEquals("alice", join("* alice ").profile.nick)
    }

    @Test
    fun `a taken nick gets a suffix on join`() {
        joined("bob")
        assertEquals("BOB-2", join("BOB", "SHA256:other").profile.nick)
    }

    @Test
    fun `a message skips the sender`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        chat.say(alice, "hi")
        assertTrue(alice.takeEvents().isEmpty())
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(alice.profile, "hi")), bob.takeEvents())
    }

    @Test
    fun `a rename reaches everyone including the person`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        chat.changeNick(alice, "carol")
        val expected = listOf<ChatEvent>(ChatEvent.Renamed("alice", alice.fingerprint, Profile("carol", alice.profile.color)))
        assertEquals(expected, alice.takeEvents())
        assertEquals(expected, bob.takeEvents())
    }

    @Test
    fun `nobody can take someone else's nick`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        chat.changeNick(alice, "BOB")
        assertEquals("alice", alice.profile.nick)
        assertEquals(listOf<ChatEvent>(ChatEvent.NickTaken("BOB")), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a person can change the case of their own nick`() {
        val alice = joined("alice")
        chat.changeNick(alice, "Alice")
        assertEquals("Alice", alice.profile.nick)
    }

    @Test
    fun `the same nick is no change`() {
        val alice = joined("alice")
        chat.changeNick(alice, "alice")
        assertTrue(alice.takeEvents().isEmpty())
    }

    @Test
    fun `the color changes only for known names`() {
        val alice = joined("alice")
        chat.changeColor(alice, "Green")
        assertEquals(NickColor.GREEN, alice.profile.color)
        assertEquals(listOf<ChatEvent>(ChatEvent.ColorSet("Green")), alice.takeEvents())
        chat.changeColor(alice, "nope")
        assertEquals(NickColor.GREEN, alice.profile.color)
        assertIs<ChatEvent.UnknownColor>(alice.takeEvents().single())
    }

    @Test
    fun `leaving is announced once and frees the nick`() {
        val alice = joined("alice")
        val bob = joined("bob")
        chat.leave(alice)
        chat.leave(alice)
        assertEquals(1, bob.takeEvents().count { it is ChatEvent.Left })
        assertEquals("alice", join("alice", "SHA256:new").profile.nick)
    }

    // A session still quitting goes on asking the chat to let its user go, while the person is back.
    @Test
    fun `a user who left and joined again is not let go by the old user leaving again`() {
        val old = joined("alice")
        chat.leave(old)
        val again = join("alice")
        chat.leave(old)
        assertSame(again, join("alice"), "the chat forgot the user who is back")
        assertEquals("alice-2", join("alice", "SHA256:other").profile.nick, "the nick of the user who is back was freed")
    }

    @Test
    fun `a user is signalled once until their events are taken`() {
        val alice = join("alice")
        val bob = joined("bob")
        assertEquals(1, signals[alice])
        alice.takeEvents()
        chat.say(bob, "one")
        chat.say(bob, "two")
        assertEquals(2, signals[alice])
    }

    @Test
    fun `a busy room loses nothing`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        repeat(100) { chat.say(bob, "m$it") }
        val events = alice.takeEvents()
        assertEquals(100, events.size)
        assertEquals(ChatEvent.Said(bob.profile, "m99"), events.last())
    }

    @Test
    fun `a past event keeps the name it happened under`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val before = alice.profile
        alice.takeEvents()
        chat.say(alice, "before")
        chat.changeNick(alice, "carol")
        assertEquals(ChatEvent.Said(before, "before"), bob.takeEvents().first())
    }
}
