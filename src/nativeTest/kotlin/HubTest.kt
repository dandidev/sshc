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

    private fun joined(nick: String) = user(nick).also { hub.join(it); it.takeAll() }

    @Test
    fun joinWelcomesTheUserAndAnnouncesToOthers() {
        val alice = joined("alice")
        val bob = user("bob")
        hub.join(bob)
        assertEquals(listOf<ChatEvent>(ChatEvent.Welcome(bob.profile)), bob.takeAll())
        assertEquals(listOf<ChatEvent>(ChatEvent.Joined(bob.profile, bob.fingerprint)), alice.takeAll())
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
        alice.takeAll()
        hub.say(alice, "hi")
        assertTrue(alice.takeAll().isEmpty())
        assertEquals(listOf<ChatEvent>(ChatEvent.Said(alice.profile, "hi")), bob.takeAll())
    }

    @Test
    fun renameReachesEveryoneIncludingTheUser() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeAll()
        hub.changeNick(alice, "carol")
        val expected = listOf<ChatEvent>(ChatEvent.Renamed("alice", alice.fingerprint, Profile("carol", ChatColor.RED)))
        assertEquals(expected, alice.takeAll())
        assertEquals(expected, bob.takeAll())
    }

    @Test
    fun cannotTakeSomeoneElsesNick() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeAll()
        hub.changeNick(alice, "BOB")
        assertEquals("alice", alice.profile.nick)
        assertEquals(listOf<ChatEvent>(ChatEvent.NickTaken("BOB")), alice.takeAll())
        assertTrue(bob.takeAll().isEmpty())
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
        assertTrue(alice.takeAll().isEmpty())
    }

    @Test
    fun changesColorOnlyForKnownNames() {
        val alice = joined("alice")
        hub.changeColor(alice, "Green")
        assertEquals(ChatColor.GREEN, alice.profile.color)
        assertEquals(listOf<ChatEvent>(ChatEvent.ColorSet("Green")), alice.takeAll())
        hub.changeColor(alice, "nope")
        assertEquals(ChatColor.GREEN, alice.profile.color)
        assertIs<ChatEvent.UnknownColor>(alice.takeAll().single())
    }

    @Test
    fun leaveIsAnnouncedOnceAndFreesTheNick() {
        val alice = joined("alice")
        val bob = joined("bob")
        hub.leave(alice)
        hub.leave(alice)
        assertEquals(1, bob.takeAll().count { it is ChatEvent.Left })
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
        alice.takeAll()
        hub.say(bob, "one")
        hub.say(bob, "two")
        assertEquals(2, signals)
    }

    @Test
    fun busyRoomLosesNothing() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeAll()
        repeat(100) { hub.say(bob, "m$it") }
        val events = alice.takeAll()
        assertEquals(100, events.size)
        assertEquals(ChatEvent.Said(bob.profile, "m99"), events.last())
    }

    @Test
    fun pastEventKeepsTheNameItHappenedUnder() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeAll()
        hub.say(alice, "before")
        hub.changeNick(alice, "carol")
        assertEquals(ChatEvent.Said(Profile("alice", ChatColor.RED), "before"), bob.takeAll().first())
    }
}
