package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.chat.Renaming
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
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
    fun `a person who is let in is told so with their name as the nick`() {
        assertEquals(Admission.Admitted("Őry Béla"), tryJoin("Őry Béla"))
        assertEquals("Őry Béla", chat.profileOrNull(presence("Őry Béla"))?.nick)
    }

    @Test
    fun `a person who is let in is welcomed and then shown the last messages of the room`() {
        val alice = joined("alice")
        say(alice, "one")
        say(alice, "two")
        val bob = join("bob")
        assertEquals(
            listOf<ChatEvent>(ChatEvent.Welcome(bob.profile), ChatEvent.Said(alice.profile, "one"), ChatEvent.Said(alice.profile, "two")),
            bob.takeEvents(),
        )
    }

    @Test
    fun `a person is shown no more than the room keeps`() {
        val alice = joined("alice")
        repeat(MAIN_ROOM_HISTORY_MESSAGES + 4) { say(alice, "m$it") }
        val bob = join("bob")
        val shown = bob.takeEvents().filterIsInstance<ChatEvent.Said>().map { it.text }
        assertEquals((4..<MAIN_ROOM_HISTORY_MESSAGES + 4).map { "m$it" }, shown)
    }

    @Test
    fun `a person who is refused is shown nothing`() {
        val alice = joined("alice")
        say(alice, "one")
        alice.takeEvents()
        tryJoin("ali\u0007ce", presence("evil"), fingerprint("evil"))
        assertNull(chat.profileOrNull(presence("evil")))
        assertTrue(alice.takeEvents().isEmpty())
    }

    @Test
    fun `a name a terminal could act on is refused and nobody hears of it`() {
        val bob = joined("bob")
        assertEquals(Admission.NickNotAllowed(rules), tryJoin("ali\u0007ce", presence("evil"), fingerprint("evil")))
        assertNull(chat.profileOrNull(presence("evil")))
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a key that is in the chat already is refused and nobody hears of it`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        assertEquals(Admission.AlreadyIn, tryJoin("someone-else", fingerprint = alice.fingerprint))
        assertEquals("alice", chat.profileOrNull(alice.presence)?.nick)
        assertTrue(alice.takeEvents().isEmpty(), "welcomed again")
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a presence that is in the chat already is refused as a key is`() {
        val alice = joined("alice")
        assertEquals(Admission.AlreadyIn, tryJoin("other", alice.presence, fingerprint("other")))
        assertEquals("alice", chat.profileOrNull(alice.presence)?.nick)
        assertNull(chat.profileOrNull(presence("other")))
    }

    @Test
    fun `a nick that is taken is refused with that nick and nobody hears of it`() {
        val bob = joined("bob")
        assertEquals(Admission.NickTaken("BOB"), tryJoin("BOB", presence("other"), fingerprint("other")))
        assertNull(chat.profileOrNull(presence("other")))
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a taken nick is told as the name asked for it`() {
        joined("bob")
        assertEquals(Admission.NickTaken("BOB"), tryJoin("BOB", presence("other"), fingerprint("other")))
    }

    @Test
    fun `a name that is no name is refused before a key that is in or a nick that is taken`() {
        val alice = joined("alice")
        assertEquals(Admission.NickNotAllowed(rules), tryJoin("ali\u0007ce", fingerprint = alice.fingerprint))
        assertEquals(Admission.AlreadyIn, tryJoin("alice", fingerprint = alice.fingerprint), "the key before the nick")
    }

    @Test
    fun `a name that is no nick as it is is refused and not tidied`() {
        for (name in listOf("* alice", " alice", "alice ", "ali\u200Bce", "a".repeat(MAX_NICK_LENGTH + 1), "")) {
            assertEquals(Admission.NickNotAllowed(rules), tryJoin(name, presence("x"), fingerprint("x")), name)
        }
        assertNull(chat.profileOrNull(presence("x")))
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
        val expected = listOf<ChatEvent>(ChatEvent.NickChanged("alice", alice.fingerprint, Profile("carol", alice.profile.color)))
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
        assertTrue(alice.takeEvents().isEmpty())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a person can change the case of their own nick`() {
        val alice = joined("alice")
        changeNick(alice, "Alice")
        assertEquals("Alice", alice.profile.nick)
    }

    @Test
    fun `a nick that is no nick as it is is refused and nobody hears of it`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        assertEquals(Renaming.NickNotAllowed("alice", rules), changeNick(alice, "ali\u200Bce"))
        assertEquals("alice", alice.profile.nick)
        assertTrue(alice.takeEvents().isEmpty())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a nick change is refused by the same rule as a join`() {
        val alice = joined("alice")
        for (name in listOf("* alice", " alice", "alice ", "a".repeat(MAX_NICK_LENGTH + 1))) {
            assertEquals(Renaming.NickNotAllowed("alice", rules), changeNick(alice, name), name)
        }
        assertEquals("alice", alice.profile.nick)
    }

    @Test
    fun `the same nick is no change and nobody hears of it`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        changeNick(alice, "alice")
        assertEquals("alice", alice.profile.nick)
        assertTrue(alice.takeEvents().isEmpty())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `the color the command brings is set and nobody hears of it`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents() // bob's join
        changeColor(alice, NickColor.GREEN)
        assertEquals(NickColor.GREEN, alice.profile.color)
        assertTrue(alice.takeEvents().isEmpty())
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
        assertEquals("alice", join("alice", presence("new"), fingerprint("new")).profile.nick)
    }

    @Test
    fun `a person who left can come in again`() {
        val old = joined("alice")
        leave(old)
        assertEquals(Admission.Admitted("alice"), tryJoin("alice"))
    }

    @Test
    fun `a newcomer gets the color the join brings`() {
        chat.apply(ChatCommand.Join(presence("alice"), fingerprint("alice"), "alice", NickColor.CYAN))
        assertEquals(NickColor.CYAN, chat.profileOrNull(presence("alice"))?.color)
    }

    @Test
    fun `a nick that changes is answered with the old nick and the new one`() {
        assertEquals(Renaming.Renamed("alice", "carol"), changeNick(joined("alice"), "carol"))
    }

    @Test
    fun `a wanted nick that is taken is answered with the nick the person keeps`() {
        val alice = joined("alice")
        joined("bob")
        assertEquals(Renaming.NickTaken("alice"), changeNick(alice, "BOB"))
    }

    @Test
    fun `a wanted nick that is no nick is answered with the nick the person keeps`() {
        assertEquals(Renaming.NickNotAllowed("alice", rules), changeNick(joined("alice"), "* alice"))
    }

    @Test
    fun `a wish for the nick the person has is answered as unchanged`() {
        assertEquals(Renaming.Unchanged("alice"), changeNick(joined("alice"), "alice"))
    }

    @Test
    fun `a new color is answered with the color`() {
        assertEquals(CommandOutcome.ColorChanged(NickColor.BLUE), changeColor(joined("alice"), NickColor.BLUE))
    }

    @Test
    fun `a message and a leave are answered as applied`() {
        val alice = joined("alice")
        assertEquals(CommandOutcome.Applied, say(alice, "hi"))
        assertEquals(CommandOutcome.Applied, leave(alice))
    }

    @Test
    fun `commands about someone not in the chat are answered as such`() {
        val commands = listOf(
            ChatCommand.Say(presence("ghost"), "hi"),
            ChatCommand.ChangeNick(presence("ghost"), "carol"),
            ChatCommand.ChangeColor(presence("ghost"), NickColor.RED),
            ChatCommand.LeaveChat(presence("ghost")),
        )
        assertEquals(List(commands.size) { CommandOutcome.NotInChat }, commands.map(chat::apply))
    }

    @Test
    fun `commands about someone not in the chat change nothing`() {
        val bob = joined("bob")
        for (command in listOf(
            ChatCommand.Say(presence("ghost"), "hi"),
            ChatCommand.ChangeNick(presence("ghost"), "bob"),
            ChatCommand.ChangeColor(presence("ghost"), NickColor.RED),
            ChatCommand.LeaveChat(presence("ghost")),
        )) chat.apply(command)
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `the same commands give the same state on two chats`() {
        val chats = List(2) { Chat(reservedFirst = '*') }
        val commands = listOf(
            ChatCommand.Join(presence("alice"), fingerprint("alice"), "alice", NickColor.RED),
            ChatCommand.Join(presence("bob"), fingerprint("bob"), "bob", NickColor.BLUE),
            ChatCommand.Say(presence("alice"), "hi"),
            ChatCommand.ChangeNick(presence("bob"), "carol"),
            ChatCommand.ChangeColor(presence("alice"), NickColor.GREEN),
            ChatCommand.LeaveChat(presence("bob")),
        )
        val events = chats.map { chat -> commands.map { chat.apply(it); chat.takeEvents() } }
        assertEquals(events[0], events[1])
        assertEquals(chats[0].profileOrNull(presence("alice")), chats[1].profileOrNull(presence("alice")))
        assertNull(chats[1].profileOrNull(presence("bob")))
    }

    @Test
    fun `events are taken once by the key of the user they are for in the order their first came`() {
        join("alice")
        join("bob")
        val taken = chat.takeEvents()
        assertEquals(listOf(presence("alice"), presence("bob")), taken.keys.toList())
        assertEquals(2, taken.getValue(presence("alice")).size, "the welcome and bob's join")
        assertTrue(chat.takeEvents().isEmpty(), "taken again")
    }

    @Test
    fun `someone who has left is given nothing more`() {
        val alice = joined("alice")
        val bob = joined("bob")
        say(bob, "hi")
        leave(alice)
        assertEquals(listOf(presence("bob")), chat.takeEvents().keys.toList())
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
