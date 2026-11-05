package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The rules of the chat room, and which events each member gets. */
class HubTest {
    private val hub = Hub()

    private fun user(nick: String, fingerprint: String = "SHA256:$nick") =
        ChatUser(fingerprint, Profile(nick, ChatColor.RED))

    private fun joined(nick: String) = user(nick).also { hub.join(it); it.takePending() }

    @Test
    fun joinWelcomesTheUserAndAnnouncesToOthers() {
        val alice = joined("alice")
        val bob = user("bob")
        hub.join(bob)
        assertEquals(listOf<ChatEvent>(ChatEvent.Welcome(bob.profile)), bob.takePending())
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(bob.profile, bob.fingerprint)), alice.takePending())
    }

    @Test
    fun takenNickGetsSuffixOnJoin() {
        joined("bob")
        val second = user("BOB", "SHA256:other")
        hub.join(second)
        assertEquals("BOB-2", second.profile.nick)
    }

    @Test
    fun saySkipsTheSender() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takePending()
        hub.say(alice, "hi")
        assertTrue(alice.takePending().isEmpty())
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(alice.profile, "hi")), bob.takePending())
    }

    @Test
    fun renameReachesEveryoneIncludingTheUser() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takePending()
        hub.changeNick(alice, "carol")
        val expected = listOf<ChatEvent>(ChatEvent.Renamed("alice", alice.fingerprint, Profile("carol", ChatColor.RED)))
        assertEquals(expected, alice.takePending())
        assertEquals(expected, bob.takePending())
    }

    @Test
    fun cannotTakeSomeoneElsesNick() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takePending()
        hub.changeNick(alice, "BOB")
        assertEquals("alice", alice.profile.nick)
        assertEquals(listOf<ChatEvent>(ChatEvent.NickTaken("BOB")), alice.takePending())
        assertTrue(bob.takePending().isEmpty())
    }

    @Test
    fun canChangeCaseOfOwnNick() {
        val alice = joined("alice")
        hub.changeNick(alice, "Alice")
        assertEquals("Alice", alice.profile.nick)
    }

    @Test
    fun sameNickIsNoChange() {
        val alice = joined("alice")
        hub.changeNick(alice, "alice")
        assertTrue(alice.takePending().isEmpty())
    }

    @Test
    fun changesColorOnlyForKnownNames() {
        val alice = joined("alice")
        hub.changeColor(alice, "Green")
        assertEquals(ChatColor.GREEN, alice.profile.color)
        assertEquals(listOf<ChatEvent>(ChatEvent.ColorSet("Green")), alice.takePending())
        hub.changeColor(alice, "nope")
        assertEquals(ChatColor.GREEN, alice.profile.color)
        assertIs<ChatEvent.UnknownColor>(alice.takePending().single())
    }

    @Test
    fun leaveIsAnnouncedOnceAndFreesTheNick() {
        val alice = joined("alice")
        val bob = joined("bob")
        hub.leave(alice)
        hub.leave(alice)
        assertEquals(1, bob.takePending().count { it is ChatEvent.Left })
        val again = user("alice", "SHA256:new")
        hub.join(again)
        assertEquals("alice", again.profile.nick)
    }

    @Test
    fun aUserIsSignalledOnceUntilTheirEventsAreTaken() {
        var signals = 0
        val alice = ChatUser("SHA256:alice", Profile("alice", ChatColor.RED), onEvents = { signals++ })
        hub.join(alice)
        val bob = joined("bob")
        assertEquals(1, signals)
        alice.takePending()
        hub.say(bob, "one")
        hub.say(bob, "two")
        assertEquals(2, signals)
    }

    @Test
    fun busyRoomLosesNothing() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takePending()
        repeat(100) { hub.say(bob, "m$it") }
        val events = alice.takePending()
        assertEquals(100, events.size)
        assertEquals(ChatEvent.Said(bob.profile, "m99"), events.last())
    }

    @Test
    fun pastEventKeepsTheNameItHappenedUnder() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takePending()
        hub.say(alice, "before")
        hub.changeNick(alice, "carol")
        assertEquals(ChatEvent.Said(Profile("alice", ChatColor.RED), "before"), bob.takePending().first())
    }
}
