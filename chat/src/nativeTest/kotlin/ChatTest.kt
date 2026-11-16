package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.ROOM_HISTORY_MESSAGES
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The chat as whoever runs it sees it: the commands applied, and the events each user gets. */
class ChatTest {
    private val signals = mutableMapOf<User, Int>()
    private val chat = Chat(onEvents = { signals[it] = (signals[it] ?: 0) + 1 })
    private var joins = 0

    private fun join(username: String, fingerprint: String = "SHA256:$username"): User {
        chat.apply(ChatCommand.Join(fingerprint, username, "join#${++joins}", NickColor.RED))
        return assertNotNull(chat.userOrNull(fingerprint), username)
    }

    private fun say(user: User, text: String) = chat.apply(ChatCommand.Say(user.fingerprint, text))

    // A private room opened by [user] writing to [nick], with the user back in the main room, as before the writer
    // went into the room; for tests of what else a room does.
    private fun openRoom(user: User, nick: String, text: String = "x") {
        sayTo(user, nick, text)
        goToMain(user)
    }

    private fun sayTo(user: User, nick: String, text: String) = chat.apply(ChatCommand.SayTo(user.fingerprint, nick, text))

    private fun goToMain(user: User) = chat.apply(ChatCommand.GoToMain(user.fingerprint))

    private fun goToPrivate(user: User, nick: String) = chat.apply(ChatCommand.GoToPrivate(user.fingerprint, nick))

    private fun leaveRoom(user: User, nick: String) = chat.apply(ChatCommand.LeaveRoom(user.fingerprint, nick))

    private fun deleteRoom(user: User, nick: String) = chat.apply(ChatCommand.DeleteRoom(user.fingerprint, nick))

    private fun listRooms(user: User) = chat.apply(ChatCommand.ListRooms(user.fingerprint))

    private fun roomWith(a: User, b: User) = RoomId.between(a.fingerprint, b.fingerprint)

    private fun changeNick(user: User, wanted: String) = chat.apply(ChatCommand.ChangeNick(user.fingerprint, wanted))

    private fun changeColor(user: User, name: String) = chat.apply(ChatCommand.ChangeColor(user.fingerprint, name, NickColor.PINK))

    private fun leave(user: User, joinId: String = user.joinId) = chat.apply(ChatCommand.LeaveChat(user.fingerprint, joinId))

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
    fun `the color changes only for known names`() {
        val alice = joined("alice")
        changeColor(alice, "Green")
        assertEquals(NickColor.GREEN, alice.profile.color)
        assertEquals(listOf<ChatEvent>(ChatEvent.ColorSet("Green")), alice.takeEvents())
        changeColor(alice, "nope")
        assertEquals(NickColor.GREEN, alice.profile.color)
        assertIs<ChatEvent.UnknownColor>(alice.takeEvents().single())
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
    fun `a random color is the one the command brings`() {
        val alice = joined("alice")
        changeColor(alice, "random")
        assertEquals(NickColor.PINK, alice.profile.color)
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
            ChatCommand.ChangeColor("SHA256:ghost", "red", NickColor.RED),
            ChatCommand.LeaveChat("SHA256:ghost", "join#1"),
            ChatCommand.GoToMain("SHA256:ghost"),
            ChatCommand.GoToPrivate("SHA256:ghost", "bob"),
            ChatCommand.LeaveRoom("SHA256:ghost", "bob"),
            ChatCommand.DeleteRoom("SHA256:ghost", "bob"),
            ChatCommand.ListRooms("SHA256:ghost"),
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
            ChatCommand.ChangeColor("SHA256:alice", "random", NickColor.GREEN),
            ChatCommand.SayTo("SHA256:alice", "carol", "psst"),
            ChatCommand.GoToPrivate("SHA256:alice", "carol"),
            ChatCommand.Say("SHA256:alice", "in private"),
            ChatCommand.GoToMain("SHA256:alice"),
            ChatCommand.GoToPrivate("SHA256:alice", "carol"),
            ChatCommand.LeaveRoom("SHA256:alice", "carol"),
            ChatCommand.GoToPrivate("SHA256:alice", "carol"),
            ChatCommand.DeleteRoom("SHA256:alice", "carol"),
            ChatCommand.ListRooms("SHA256:alice"),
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

    @Test
    fun `a private message brings its recipient a notice without the text and nobody else anything`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        sayTo(alice, "bob", "szia")
        val heard = bob.takeEvents()
        assertEquals(listOf(ChatEvent.PrivateNotice(alice.profile, alice.fingerprint)), heard.filterIsInstance<ChatEvent.PrivateNotice>())
        assertTrue(heard.none { it is ChatEvent.Said }, "the recipient got the text")
        assertTrue(carol.takeEvents().none { it is ChatEvent.Said || it is ChatEvent.PrivateNotice }, "someone else heard of it")
    }

    @Test
    fun `a private line carries the other person as each viewer sees them and the history does too`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "psst")
        goToPrivate(bob, "alice")
        assertEquals(
            ChatEvent.Said(alice.profile, "psst", partner = alice.profile),
            bob.takeEvents().filterIsInstance<ChatEvent.Said>().single(),
        )
        goToMain(alice)
        alice.takeEvents()
        goToPrivate(alice, "bob")
        assertEquals(
            ChatEvent.Said(alice.profile, "psst", partner = bob.profile),
            alice.takeEvents().filterIsInstance<ChatEvent.Said>().single(),
        )
    }

    @Test
    fun `writing to someone brings the sender into the room with the line shown`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        sayTo(alice, "bob", "szia")
        assertEquals(CurrentRoom.Private(roomWith(alice, bob), bob.profile), alice.currentRoom)
        assertEquals(
            listOf<ChatEvent>(ChatEvent.WentTo(alice.currentRoom), ChatEvent.Said(alice.profile, "szia", partner = bob.profile)),
            alice.takeEvents(),
        )
        assertEquals(listOf<ChatEvent>(ChatEvent.Left(alice.profile, alice.fingerprint)), carol.takeEvents())
        assertEquals(
            listOf<ChatEvent>(ChatEvent.PrivateNotice(alice.profile, alice.fingerprint), ChatEvent.Left(alice.profile, alice.fingerprint)),
            bob.takeEvents(),
        )
    }

    @Test
    fun `after writing to someone the next lines go to the room and not to the main room`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        sayTo(alice, "bob", "szia")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        say(alice, "again")
        assertEquals(listOf<ChatEvent>(ChatEvent.PrivateNotice(alice.profile, alice.fingerprint)), bob.takeEvents())
        assertTrue(carol.takeEvents().isEmpty(), "the main room heard it")
    }

    @Test
    fun `writing again to the person whose room the sender is in changes nothing more for the sender`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "one")
        alice.takeEvents()
        sayTo(alice, "bob", "two")
        assertTrue(alice.takeEvents().isEmpty())
        assertEquals(listOf("one", "two"), chat.privateRoomOrNull(roomWith(alice, bob))?.history?.map { it.text })
    }

    @Test
    fun `writing to someone from another private room moves the sender there and keeps the first room`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        sayTo(alice, "carol", "first")
        sayTo(alice, "bob", "second")
        assertEquals(CurrentRoom.Private(roomWith(alice, bob), bob.profile), alice.currentRoom)
        assertTrue(alice in assertNotNull(chat.privateRoomOrNull(roomWith(alice, carol))).users, "she left the first room")
    }

    @Test
    fun `a write refused by the limit does not move the sender`() {
        val (alice, _) = aliceWithAllHerRooms()
        goToMain(alice)
        alice.takeEvents()
        sayTo(alice, "u$MAX_PRIVATE_ROOMS_PER_USER", "one more")
        assertEquals(listOf<ChatEvent>(ChatEvent.TooManyConversations), alice.takeEvents())
        assertEquals(CurrentRoom.Main, alice.currentRoom)
    }

    @Test
    fun `every private message brings its own notice`() {
        val alice = joined("alice")
        val bob = joined("bob")
        bob.takeEvents()
        sayTo(alice, "bob", "one")
        sayTo(alice, "bob", "two")
        assertEquals(2, bob.takeEvents().count { it is ChatEvent.PrivateNotice })
    }

    @Test
    fun `the recipient is found by nick in any letter case`() {
        val alice = joined("alice")
        val bob = joined("bob")
        bob.takeEvents()
        sayTo(alice, "BOB", "szia")
        assertIs<ChatEvent.PrivateNotice>(bob.takeEvents().filterIsInstance<ChatEvent.PrivateNotice>().single())
    }

    @Test
    fun `a private message to someone not logged in tells only the sender`() {
        val alice = joined("alice")
        val bob = joined("bob")
        listOf(alice, bob).forEach { it.takeEvents() }
        sayTo(alice, "carol", "szia")
        assertEquals(listOf<ChatEvent>(ChatEvent.NotHere("carol")), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a private message to yourself is refused`() {
        val alice = joined("alice")
        sayTo(alice, "Alice", "szia")
        assertEquals(listOf<ChatEvent>(ChatEvent.NotToYourself), alice.takeEvents())
        assertNull(chat.privateRoomOrNull(RoomId.between(alice.fingerprint, alice.fingerprint)))
    }

    @Test
    fun `the first private message opens the room of the two`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "szia")
        val room = assertNotNull(chat.privateRoomOrNull(RoomId.between(bob.fingerprint, alice.fingerprint)))
        assertEquals(setOf(alice, bob), room.users)
    }

    @Test
    fun `a user who leaves the chat closes their private rooms and the other is told`() {
        val alice = joined("alice")
        val bob = joined("bob")
        openRoom(alice, "bob", "szia")
        bob.takeEvents()
        leave(alice)
        assertEquals(
            listOf<ChatEvent>(ChatEvent.Left(alice.profile, alice.fingerprint), ChatEvent.ConversationClosed(alice.profile)),
            bob.takeEvents(),
        )
        assertNull(chat.privateRoomOrNull(RoomId.between(alice.fingerprint, bob.fingerprint)))
    }

    @Test
    fun `the private room is gone when both have left the chat`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "szia")
        leave(alice)
        leave(bob)
        assertNull(chat.privateRoomOrNull(RoomId.between(alice.fingerprint, bob.fingerprint)))
    }

    @Test
    fun `a message opens a fresh room for a user who came back after leaving the chat`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "szia")
        leave(alice)
        val again = joined("alice")
        sayTo(bob, "alice", "hello")
        val room = assertNotNull(chat.privateRoomOrNull(RoomId.between(alice.fingerprint, bob.fingerprint)))
        assertEquals(setOf(again, bob), room.users)
        assertEquals(listOf("hello"), room.history.map { it.text }, "the old room's history came back")
        assertIs<ChatEvent.PrivateNotice>(again.takeEvents().filterIsInstance<ChatEvent.PrivateNotice>().single())
    }

    @Test
    fun `going to a private room leaves the main room shows the room with its history and the main room sees the departure`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        openRoom(alice, "bob", "szia")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        goToPrivate(bob, "alice")
        assertEquals(CurrentRoom.Private(roomWith(alice, bob), alice.profile), bob.currentRoom)
        assertEquals(listOf<ChatEvent>(ChatEvent.WentTo(bob.currentRoom), ChatEvent.Said(alice.profile, "szia", partner = alice.profile)), bob.takeEvents())
        val left = listOf<ChatEvent>(ChatEvent.Left(bob.profile, bob.fingerprint))
        assertEquals(left, alice.takeEvents())
        assertEquals(left, carol.takeEvents())
    }

    @Test
    fun `going back to the main room joins it again with its last messages and keeps the private room`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        say(alice, "hello main")
        sayTo(alice, "bob", "szia")
        goToPrivate(bob, "alice")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        goToMain(bob)
        assertEquals(CurrentRoom.Main, bob.currentRoom)
        assertEquals(listOf<ChatEvent>(ChatEvent.WentTo(CurrentRoom.Main), ChatEvent.Said(alice.profile, "hello main")), bob.takeEvents())
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(bob.profile, bob.fingerprint)), carol.takeEvents())
        assertTrue(bob in assertNotNull(chat.privateRoomOrNull(roomWith(alice, bob))).users)
    }

    @Test
    fun `in a private room a user gets nothing said in the main room`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        openRoom(alice, "bob", "szia")
        goToPrivate(bob, "alice")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        say(carol, "hi main")
        assertTrue(bob.takeEvents().isEmpty())
        assertIs<ChatEvent.Said>(alice.takeEvents().single())
    }

    @Test
    fun `a line in a private room reaches the other as it is when they are in the room and is remembered`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "one")
        goToPrivate(alice, "bob")
        goToPrivate(bob, "alice")
        listOf(alice, bob).forEach { it.takeEvents() }
        say(alice, "two")
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(alice.profile, "two", partner = alice.profile)), bob.takeEvents())
        assertTrue(alice.takeEvents().isEmpty())
        assertEquals(listOf("one", "two"), chat.privateRoomOrNull(roomWith(alice, bob))?.history?.map { it.text })
    }

    @Test
    fun `a line in a private room brings the other who is elsewhere a notice`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "one")
        goToPrivate(alice, "bob")
        listOf(alice, bob).forEach { it.takeEvents() }
        say(alice, "two")
        assertEquals(listOf<ChatEvent>(ChatEvent.PrivateNotice(alice.profile, alice.fingerprint)), bob.takeEvents())
        assertEquals(listOf("one", "two"), chat.privateRoomOrNull(roomWith(alice, bob))?.history?.map { it.text })
    }

    @Test
    fun `when the other leaves the chat the user in the room is told and is back in the main room`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        say(carol, "main line")
        sayTo(alice, "bob", "one")
        goToPrivate(alice, "bob")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        leave(bob)
        assertEquals(CurrentRoom.Main, alice.currentRoom)
        assertEquals(
            listOf(ChatEvent.ConversationClosed(bob.profile), ChatEvent.WentTo(CurrentRoom.Main), ChatEvent.Said(carol.profile, "main line")),
            alice.takeEvents(),
        )
        assertEquals(
            listOf<ChatEvent>(ChatEvent.Left(bob.profile, bob.fingerprint), ChatEvent.Joined(alice.profile, alice.fingerprint)),
            carol.takeEvents(),
        )
        assertNull(chat.privateRoomOrNull(roomWith(alice, bob)))
    }

    @Test
    fun `going to someone with no conversation tells only the user and leaves them where they are`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        goToPrivate(alice, "bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.NoConversation("bob")), alice.takeEvents())
        assertEquals(CurrentRoom.Main, alice.currentRoom)
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `going to someone not logged in or to yourself is refused`() {
        val alice = joined("alice")
        goToPrivate(alice, "carol")
        goToPrivate(alice, "ALICE")
        assertEquals(listOf<ChatEvent>(ChatEvent.NotHere("carol"), ChatEvent.NotToYourself), alice.takeEvents())
        assertEquals(CurrentRoom.Main, alice.currentRoom)
    }

    @Test
    fun `going to a room shows only its last messages`() {
        val alice = joined("alice")
        val bob = joined("bob")
        repeat(ROOM_HISTORY_MESSAGES + 5) { sayTo(alice, "bob", "m$it") }
        bob.takeEvents()
        goToPrivate(bob, "alice")
        val said = bob.takeEvents().filterIsInstance<ChatEvent.Said>()
        assertEquals(ROOM_HISTORY_MESSAGES, said.size)
        assertEquals("m5", said.first().text)
    }

    @Test
    fun `going to the room you are in changes nothing`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        goToMain(alice)
        assertTrue(alice.takeEvents().isEmpty() && bob.takeEvents().isEmpty(), "going to the main room from it did something")
        sayTo(alice, "bob", "x")
        goToPrivate(alice, "bob")
        listOf(alice, bob).forEach { it.takeEvents() }
        goToPrivate(alice, "bob")
        assertTrue(alice.takeEvents().isEmpty())
    }

    @Test
    fun `a rename is told once to everyone who shares a room with the person and prompts follow it`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        sayTo(alice, "bob", "x")
        goToPrivate(alice, "bob")
        goToPrivate(bob, "alice")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        changeNick(alice, "ally")
        val renamed = listOf<ChatEvent>(ChatEvent.Renamed("alice", alice.fingerprint, alice.profile))
        assertEquals(renamed, alice.takeEvents())
        assertEquals(renamed, bob.takeEvents())
        assertTrue(carol.takeEvents().isEmpty(), "someone in #main heard of a rename in a private room")
        assertEquals(CurrentRoom.Private(roomWith(alice, bob), alice.profile), bob.currentRoom)
        changeColor(alice, "green")
        assertEquals(CurrentRoom.Private(roomWith(alice, bob), alice.profile), bob.currentRoom)
    }

    @Test
    fun `a user who leaves the chat from a private room closes it for the other and the main room hears only of the other coming back`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        sayTo(alice, "bob", "x")
        goToPrivate(alice, "bob")
        goToPrivate(bob, "alice")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        leave(alice)
        assertEquals(listOf<ChatEvent>(ChatEvent.ConversationClosed(alice.profile), ChatEvent.WentTo(CurrentRoom.Main)), bob.takeEvents())
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(bob.profile, bob.fingerprint)), carol.takeEvents())
    }

    @Test
    fun `after leaving the chat and coming back the old room is gone`() {
        val alice = joined("alice")
        joined("bob")
        sayTo(alice, "bob", "x")
        leave(alice)
        val again = joined("alice")
        goToPrivate(again, "bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.NoConversation("bob")), again.takeEvents())
    }

    @Test
    fun `joining again keeps the room the user was in`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "x")
        goToPrivate(alice, "bob")
        val room = alice.currentRoom
        assertSame(alice, join("alice"))
        assertEquals(room, alice.currentRoom)
    }

    @Test
    fun `a member of a private room who is elsewhere hears nothing of a rename in it but is told when it closes`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "x")
        goToPrivate(alice, "bob")
        bob.takeEvents()
        changeNick(alice, "ally")
        assertTrue(bob.takeEvents().isEmpty(), "heard of the rename")
        leave(alice)
        assertEquals(listOf<ChatEvent>(ChatEvent.ConversationClosed(alice.profile)), bob.takeEvents())
    }

    @Test
    fun `leaving a private room tells the user and the other and keeps the room for the other`() {
        val alice = joined("alice")
        val bob = joined("bob")
        openRoom(alice, "bob", "x")
        listOf(alice, bob).forEach { it.takeEvents() }
        leaveRoom(alice, "bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.YouLeftConversation(bob.profile)), alice.takeEvents())
        assertEquals(listOf<ChatEvent>(ChatEvent.ConversationLeft(alice.profile)), bob.takeEvents())
        assertEquals(setOf(bob), chat.privateRoomOrNull(roomWith(alice, bob))?.users)
    }

    @Test
    fun `leaving the room you are in brings you back to the main room with its last messages`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        say(carol, "main line")
        sayTo(alice, "bob", "x")
        goToPrivate(alice, "bob")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        leaveRoom(alice, "bob")
        assertEquals(CurrentRoom.Main, alice.currentRoom)
        assertEquals(
            listOf(ChatEvent.YouLeftConversation(bob.profile), ChatEvent.WentTo(CurrentRoom.Main), ChatEvent.Said(carol.profile, "main line")),
            alice.takeEvents(),
        )
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(alice.profile, alice.fingerprint)), carol.takeEvents())
    }

    @Test
    fun `the room is gone when both have left it and the second to leave tells nobody`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "x")
        leaveRoom(alice, "bob")
        listOf(alice, bob).forEach { it.takeEvents() }
        leaveRoom(bob, "alice")
        assertEquals(listOf<ChatEvent>(ChatEvent.YouLeftConversation(alice.profile)), bob.takeEvents())
        assertTrue(alice.takeEvents().isEmpty(), "someone who had left heard of it")
        assertNull(chat.privateRoomOrNull(roomWith(alice, bob)))
    }

    @Test
    fun `a user who left goes back to the room and is a member again`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "x")
        leaveRoom(alice, "bob")
        assertEquals(setOf(bob), chat.privateRoomOrNull(roomWith(alice, bob))?.users, "she is still a member")
        alice.takeEvents()
        goToPrivate(alice, "bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.WentTo(alice.currentRoom), ChatEvent.Said(alice.profile, "x", partner = bob.profile)), alice.takeEvents())
        assertEquals(setOf(alice, bob), chat.privateRoomOrNull(roomWith(alice, bob))?.users)
    }

    @Test
    fun `a message from the other opens the room again for a user who left and brings a notice`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "x")
        leaveRoom(alice, "bob")
        assertEquals(setOf(bob), chat.privateRoomOrNull(roomWith(alice, bob))?.users, "she is still a member")
        listOf(alice, bob).forEach { it.takeEvents() }
        sayTo(bob, "alice", "are you there")
        assertEquals(listOf(ChatEvent.PrivateNotice(bob.profile, bob.fingerprint)), alice.takeEvents().filterIsInstance<ChatEvent.PrivateNotice>())
        assertEquals(setOf(alice, bob), chat.privateRoomOrNull(roomWith(alice, bob))?.users)
    }

    @Test
    fun `leaving a room you already left or have none with is refused`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        leaveRoom(alice, "bob")
        sayTo(alice, "bob", "x")
        leaveRoom(alice, "bob")
        alice.takeEvents()
        leaveRoom(alice, "bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.NoConversation("bob")), alice.takeEvents())
        leaveRoom(alice, "carol")
        leaveRoom(alice, "ALICE")
        assertEquals(listOf<ChatEvent>(ChatEvent.NotHere("carol"), ChatEvent.NotToYourself), alice.takeEvents())
    }

    @Test
    fun `deleting a private room removes it for both and tells the other`() {
        val alice = joined("alice")
        val bob = joined("bob")
        openRoom(alice, "bob", "x")
        listOf(alice, bob).forEach { it.takeEvents() }
        deleteRoom(alice, "bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.YouDeletedConversation(bob.profile)), alice.takeEvents())
        assertEquals(listOf<ChatEvent>(ChatEvent.ConversationDeleted(alice.profile)), bob.takeEvents())
        assertNull(chat.privateRoomOrNull(roomWith(alice, bob)))
    }

    @Test
    fun `deleting the room brings back to the main room those who are in it`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        say(carol, "main line")
        sayTo(alice, "bob", "x")
        goToPrivate(alice, "bob")
        goToPrivate(bob, "alice")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        deleteRoom(alice, "bob")
        val backInMain = listOf(ChatEvent.WentTo(CurrentRoom.Main), ChatEvent.Said(carol.profile, "main line"))
        assertEquals(CurrentRoom.Main, alice.currentRoom)
        assertEquals(CurrentRoom.Main, bob.currentRoom)
        assertEquals(
            listOf<ChatEvent>(ChatEvent.YouDeletedConversation(bob.profile)) + backInMain + ChatEvent.Joined(bob.profile, bob.fingerprint),
            alice.takeEvents(),
        )
        assertEquals(listOf<ChatEvent>(ChatEvent.ConversationDeleted(alice.profile)) + backInMain, bob.takeEvents())
        assertEquals(
            listOf<ChatEvent>(ChatEvent.Joined(alice.profile, alice.fingerprint), ChatEvent.Joined(bob.profile, bob.fingerprint)),
            carol.takeEvents(),
        )
    }

    @Test
    fun `a user can delete a room the other has left and nobody is told`() {
        val alice = joined("alice")
        val bob = joined("bob")
        openRoom(alice, "bob", "x")
        leaveRoom(bob, "alice")
        listOf(alice, bob).forEach { it.takeEvents() }
        deleteRoom(alice, "bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.YouDeletedConversation(bob.profile)), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty(), "someone who had left heard of it")
        assertNull(chat.privateRoomOrNull(roomWith(alice, bob)))
    }

    @Test
    fun `after a delete the room cannot be entered and a new message opens a fresh one without the history`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "old")
        deleteRoom(alice, "bob")
        alice.takeEvents()
        goToPrivate(alice, "bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.NoConversation("bob")), alice.takeEvents())
        sayTo(bob, "alice", "new")
        alice.takeEvents()
        goToPrivate(alice, "bob")
        assertEquals(listOf<ChatEvent>(ChatEvent.WentTo(alice.currentRoom), ChatEvent.Said(bob.profile, "new", partner = bob.profile)), alice.takeEvents())
    }

    @Test
    fun `deleting a room with nobody called so with yourself or with no room is refused`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        deleteRoom(alice, "bob")
        deleteRoom(alice, "carol")
        deleteRoom(alice, "ALICE")
        assertEquals(
            listOf<ChatEvent>(ChatEvent.NoConversation("bob"), ChatEvent.NotHere("carol"), ChatEvent.NotToYourself),
            alice.takeEvents(),
        )
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `the rooms are listed in the order they opened with the current one marked`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val carol = joined("carol")
        sayTo(alice, "bob", "x")
        sayTo(carol, "alice", "y")
        goToPrivate(alice, "bob")
        listOf(alice, bob, carol).forEach { it.takeEvents() }
        listRooms(alice)
        val expected = ChatEvent.Rooms(
            isMainCurrent = false,
            conversations = listOf(Conversation(bob.profile, isCurrent = true), Conversation(carol.profile, isCurrent = false)),
        )
        assertEquals(listOf<ChatEvent>(expected), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty() && carol.takeEvents().isEmpty(), "someone else heard of it")
    }

    @Test
    fun `with no private room the list holds only the main room`() {
        val alice = joined("alice")
        listRooms(alice)
        assertEquals(listOf<ChatEvent>(ChatEvent.Rooms(isMainCurrent = true, conversations = emptyList())), alice.takeEvents())
    }

    @Test
    fun `a room closed by the other leaving the chat is no longer listed`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "x")
        leave(bob)
        alice.takeEvents()
        listRooms(alice)
        assertEquals(listOf<ChatEvent>(ChatEvent.Rooms(isMainCurrent = true, conversations = emptyList())), alice.takeEvents())
    }

    @Test
    fun `a room the user left is not listed for them but is for the other`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "x")
        leaveRoom(alice, "bob")
        listOf(alice, bob).forEach { it.takeEvents() }
        listRooms(alice)
        listRooms(bob)
        assertEquals(listOf<ChatEvent>(ChatEvent.Rooms(isMainCurrent = true, conversations = emptyList())), alice.takeEvents())
        val forBob = ChatEvent.Rooms(isMainCurrent = true, conversations = listOf(Conversation(alice.profile, isCurrent = false)))
        assertEquals(listOf<ChatEvent>(forBob), bob.takeEvents())
    }

    // Alice with a private room with each of the first [MAX_PRIVATE_ROOMS_PER_USER] others, and one more user.
    private fun aliceWithAllHerRooms(): Pair<User, List<User>> {
        val alice = joined("alice")
        val others = List(MAX_PRIVATE_ROOMS_PER_USER + 1) { joined("u$it") }
        for (other in others.take(MAX_PRIVATE_ROOMS_PER_USER)) openRoom(alice, other.profile.nick, "hi")
        (others + alice).forEach { it.takeEvents() }
        return alice to others
    }

    @Test
    fun `a user who belongs to the most private rooms cannot open another and only they are told`() {
        val (alice, others) = aliceWithAllHerRooms()
        val extra = others.last()
        sayTo(alice, "u$MAX_PRIVATE_ROOMS_PER_USER", "one more")
        assertEquals(listOf<ChatEvent>(ChatEvent.TooManyConversations), alice.takeEvents())
        assertTrue(extra.takeEvents().isEmpty(), "the other heard of it")
        assertNull(chat.privateRoomOrNull(roomWith(alice, extra)))
    }

    @Test
    fun `leaving a room frees a place for a new one`() {
        val (alice, others) = aliceWithAllHerRooms()
        leaveRoom(alice, "u0")
        alice.takeEvents()
        sayTo(alice, "u$MAX_PRIVATE_ROOMS_PER_USER", "now there is room")
        assertTrue(alice.takeEvents().none { it is ChatEvent.TooManyConversations })
        assertIs<ChatEvent.PrivateNotice>(others.last().takeEvents().filterIsInstance<ChatEvent.PrivateNotice>().single())
    }

    @Test
    fun `going to a room the user had left needs a free place`() {
        val (alice, _) = aliceWithAllHerRooms()
        leaveRoom(alice, "u0")
        openRoom(alice, "u$MAX_PRIVATE_ROOMS_PER_USER", "takes the free place")
        alice.takeEvents()
        goToPrivate(alice, "u0")
        assertEquals(listOf<ChatEvent>(ChatEvent.TooManyConversations), alice.takeEvents())
        assertEquals(CurrentRoom.Main, alice.currentRoom)
    }

    @Test
    fun `a room the person had left closes too and the other is told`() {
        val alice = joined("alice")
        val bob = joined("bob")
        sayTo(alice, "bob", "x")
        leaveRoom(alice, "bob")
        listOf(alice, bob).forEach { it.takeEvents() }
        leave(alice)
        assertEquals(listOf<ChatEvent>(ChatEvent.ConversationClosed(alice.profile)), bob.takeEvents().filterIsInstance<ChatEvent.ConversationClosed>())
        assertNull(chat.privateRoomOrNull(roomWith(alice, bob)))
    }

    @Test
    fun `going to the main room does not close the private room`() {
        val alice = joined("alice")
        val bob = joined("bob")
        openRoom(alice, "bob", "x")
        goToPrivate(alice, "bob")
        goToMain(alice)
        assertEquals(setOf(alice, bob), chat.privateRoomOrNull(roomWith(alice, bob))?.users)
        bob.takeEvents()
        openRoom(bob, "alice", "still here")
        assertTrue(alice.takeEvents().any { it is ChatEvent.PrivateNotice })
    }

    @Test
    fun `the places a person's rooms held are free once they have left the chat`() {
        val (alice, others) = aliceWithAllHerRooms()
        leave(others.first())
        alice.takeEvents()
        sayTo(alice, "u$MAX_PRIVATE_ROOMS_PER_USER", "now there is room")
        assertTrue(alice.takeEvents().none { it is ChatEvent.TooManyConversations }, "still refused")
    }

    @Test
    fun `a message to someone whose room the user had left needs a free place too`() {
        val (alice, others) = aliceWithAllHerRooms()
        leaveRoom(alice, "u0")
        sayTo(alice, "u$MAX_PRIVATE_ROOMS_PER_USER", "takes the free place")
        (others + alice).forEach { it.takeEvents() }
        sayTo(alice, "u0", "back again")
        assertEquals(listOf<ChatEvent>(ChatEvent.TooManyConversations), alice.takeEvents())
        assertTrue(others.first().takeEvents().isEmpty(), "the other got the message")
        assertFalse(alice in assertNotNull(chat.privateRoomOrNull(roomWith(alice, others.first()))).users)
    }

    @Test
    fun `a room someone else opens is not refused by the limit and a room the user belongs to never is`() {
        val (alice, others) = aliceWithAllHerRooms()
        sayTo(others.last(), "alice", "hello")
        assertIs<ChatEvent.PrivateNotice>(alice.takeEvents().filterIsInstance<ChatEvent.PrivateNotice>().single())
        sayTo(alice, "u0", "again")
        assertTrue(alice.takeEvents().none { it is ChatEvent.TooManyConversations })
    }
}
