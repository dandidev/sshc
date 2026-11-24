package io.github.dandidev.sshc.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The chat as whoever runs it sees it: the commands applied, and the events each user gets. */
class ChatTest : ChatTestBase() {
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
        chat.apply(ChatCommand.Join("SHA256:evil", "ali\u0007ce", "join#evil", NickColor.RED))
        assertNull(chat.userOrNull("SHA256:evil"))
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
        changeNick(alice, "ally")
        assertEquals("ally", join("someone-else", alice.fingerprint).profile.nick)
    }

    @Test
    fun `joining again with the same key still refuses a name a terminal could act on`() {
        val alice = joined("alice")
        chat.apply(ChatCommand.Join(alice.fingerprint, "ali\u0007ce", "join#evil", NickColor.RED))
        assertTrue(alice.takeEvents().isEmpty(), "welcomed again")
    }

    @Test
    fun `a user who joined again is still in the room`() {
        val alice = joined("alice")
        val bob = joined("bob")
        join("alice").takeEvents()
        say(bob, "hi")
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
        say(alice, "hi")
        assertTrue(alice.takeEvents().isEmpty())
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(alice.profile, "hi")), bob.takeEvents())
    }

    @Test
    fun `a rename reaches everyone including the person`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        changeNick(alice, "carol")
        val expected = listOf<ChatEvent>(ChatEvent.Renamed("alice", alice.fingerprint, Profile("carol", alice.profile.color)))
        assertEquals(expected, alice.takeEvents())
        assertEquals(expected, bob.takeEvents())
    }

    @Test
    fun `nobody can take someone else's nick`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        changeNick(alice, "BOB")
        assertEquals("alice", alice.profile.nick)
        assertEquals(listOf<ChatEvent>(ChatEvent.NickTaken("BOB")), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a person can change the case of their own nick`() {
        val alice = joined("alice")
        changeNick(alice, "Alice")
        assertEquals("Alice", alice.profile.nick)
    }

    @Test
    fun `the same nick is no change`() {
        val alice = joined("alice")
        changeNick(alice, "alice")
        assertTrue(alice.takeEvents().isEmpty())
    }

    @Test
    fun `the color the command brings is set and only the user is told`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents() // bob's join
        changeColor(alice, NickColor.GREEN)
        assertEquals(NickColor.GREEN, alice.profile.color)
        assertEquals(listOf<ChatEvent>(ChatEvent.ColorSet(NickColor.GREEN)), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a message after a new color shows the new color`() {
        val alice = joined("alice")
        val bob = joined("bob")
        changeColor(alice, NickColor.PINK)
        say(alice, "hi")
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(Profile("alice", NickColor.PINK), "hi")), bob.takeEvents())
    }

    @Test
    fun `leaving is announced once and frees the nick`() {
        val alice = joined("alice")
        val bob = joined("bob")
        leave(alice)
        leave(alice)
        assertEquals(1, bob.takeEvents().count { it is ChatEvent.Left })
        assertEquals("alice", join("alice", "SHA256:new").profile.nick)
    }

    // A visit still quitting may ask again to let its user go, while the person is back.
    @Test
    fun `a user who left and joined again is not let go by the old join leaving again`() {
        val old = joined("alice")
        val oldJoin = old.joinId
        leave(old)
        val again = join("alice")
        leave(again, oldJoin)
        assertSame(again, join("alice"), "the chat forgot the user who is back")
        assertEquals("alice-2", join("alice", "SHA256:other").profile.nick, "the nick of the user who is back was freed")
    }

    @Test
    fun `a new login with the same key takes over the join and only its leave counts`() {
        val first = joined("alice")
        val firstJoin = first.joinId
        val second = join("alice")
        leave(second, firstJoin)
        assertSame(second, chat.userOrNull(second.fingerprint))
        leave(second)
        assertNull(chat.userOrNull(second.fingerprint))
    }

    @Test
    fun `a newcomer gets the color the join brings`() {
        chat.apply(ChatCommand.Join("SHA256:alice", "alice", "join#1", NickColor.CYAN))
        assertEquals(NickColor.CYAN, chat.userOrNull("SHA256:alice")?.profile?.color)
    }

    @Test
    fun `commands about someone not in the chat change nothing`() {
        val bob = joined("bob")
        for (command in listOf(
            ChatCommand.Say("SHA256:ghost", "hi"),
            ChatCommand.ChangeNick("SHA256:ghost", "bob"),
            ChatCommand.ChangeColor("SHA256:ghost", NickColor.RED),
            ChatCommand.LeaveChat("SHA256:ghost", "join#1"),
        )) chat.apply(command)
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `the same commands give the same state on two chats`() {
        val events = List(2) { mutableListOf<ChatEvent>() }
        val chats = List(2) { index -> Chat(onEvents = { events[index] += it.takeEvents() }) }
        val commands = listOf(
            ChatCommand.Join("SHA256:alice", "alice", "a#1", NickColor.RED),
            ChatCommand.Join("SHA256:bob", "alice", "b#1", NickColor.BLUE),
            ChatCommand.Say("SHA256:alice", "hi"),
            ChatCommand.ChangeNick("SHA256:bob", "carol"),
            ChatCommand.ChangeColor("SHA256:alice", NickColor.GREEN),
            ChatCommand.LeaveChat("SHA256:bob", "b#1"),
        )
        for (chat in chats) commands.forEach(chat::apply)
        assertEquals(events[0], events[1])
        assertEquals(chats[0].userOrNull("SHA256:alice")?.profile, chats[1].userOrNull("SHA256:alice")?.profile)
        assertNull(chats[1].userOrNull("SHA256:bob"))
    }

    @Test
    fun `a user is signalled once until their events are taken`() {
        val alice = join("alice")
        val bob = joined("bob")
        assertEquals(1, signals[alice])
        alice.takeEvents()
        say(bob, "one")
        say(bob, "two")
        assertEquals(2, signals[alice])
    }

    @Test
    fun `a busy room loses nothing`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        repeat(100) { say(bob, "m$it") }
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
        say(alice, "before")
        changeNick(alice, "carol")
        assertEquals(ChatEvent.Said(before, "before"), bob.takeEvents().first())
    }
}
