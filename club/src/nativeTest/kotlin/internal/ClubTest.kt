package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.NickRefusal
import io.github.dandidev.sshc.club.Profile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The club as whoever runs it sees it: the commands applied, and the events each user gets. */
class ClubTest : ClubTestBase() {
    @Test
    fun `join welcomes the person and announces them to the others`() {
        val alice = joined("alice")
        val bob = join("bob")
        assertEquals(listOf<ClubEvent>(ClubEvent.Welcome(bob.profile)), bob.takeEvents())
        assertEquals(listOf<ClubEvent>(ClubEvent.Joined(bob.profile, bob.fingerprint)), alice.takeEvents())
    }

    @Test
    fun `a person who is let in is told so with their name as the nick`() {
        val person = tryJoin("Őry Béla")
        assertEquals(listOf<ClubEvent>(ClubEvent.Welcome(Profile(nick("Őry Béla"), NickColor.RED))), person.takeEvents())
    }

    @Test
    fun `a person who is let in is welcomed and then shown the last messages of the room`() {
        val alice = joined("alice")
        say(alice, "one")
        say(alice, "two")
        val bob = join("bob")
        assertEquals(
            listOf<ClubEvent>(ClubEvent.Welcome(bob.profile), ClubEvent.Said(alice.profile, "one"), ClubEvent.Said(alice.profile, "two")),
            bob.takeEvents(),
        )
    }

    @Test
    fun `a person is shown no more than the room keeps`() {
        val alice = joined("alice")
        repeat(MAIN_ROOM_HISTORY_MESSAGES + 4) { say(alice, "m$it") }
        val bob = join("bob")
        val shown = bob.takeEvents().filterIsInstance<ClubEvent.Said>().map { it.text }
        assertEquals((4..<MAIN_ROOM_HISTORY_MESSAGES + 4).map { "m$it" }, shown)
    }

    @Test
    fun `a person who is refused is shown nothing`() {
        val alice = joined("alice")
        say(alice, "one")
        alice.takeEvents()
        tryJoin("ALICE", presence("other"), fingerprint("other"))
        assertTrue(alice.takeEvents().isEmpty())
    }

    @Test
    fun `a key that is in the club already is refused and nobody hears of it`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        val again = tryJoin("someone-else", presence("again"), alice.fingerprint)
        assertEquals(listOf<ClubEvent>(ClubEvent.JoinRefused(JoinRefusal.AlreadyIn)), again.takeEvents(), "told to who asked")
        assertEquals("alice", alice.profile.nick.toString())
        assertTrue(alice.takeEvents().isEmpty(), "told what is meant for the one who asked")
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a presence that is in the club already is refused as a key is`() {
        val alice = joined("alice")
        tryJoin("other", alice.presence, fingerprint("other"))
        assertEquals(listOf<ClubEvent>(ClubEvent.JoinRefused(JoinRefusal.AlreadyIn)), alice.takeEvents())
        assertEquals("alice", alice.profile.nick.toString())
    }

    @Test
    fun `a nick that is taken is refused with that nick and nobody hears of it`() {
        val bob = joined("bob")
        val other = tryJoin("BOB", presence("other"), fingerprint("other"))
        assertEquals(listOf<ClubEvent>(ClubEvent.JoinRefused(JoinRefusal.NickTaken(nick("BOB")))), other.takeEvents())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a taken nick is told as the name asked for it`() {
        joined("bob")
        val other = tryJoin("BOB", presence("other"), fingerprint("other"))
        assertEquals(listOf<ClubEvent>(ClubEvent.JoinRefused(JoinRefusal.NickTaken(nick("BOB")))), other.takeEvents())
    }

    @Test
    fun `a key that is in is refused before the nick is looked at`() {
        val alice = joined("alice")
        val second = tryJoin("alice", presence("second"), alice.fingerprint)
        assertEquals(listOf<ClubEvent>(ClubEvent.JoinRefused(JoinRefusal.AlreadyIn)), second.takeEvents())
    }

    @Test
    fun `a message goes to the others and its sender is only told it is said`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        say(alice, "hi")
        assertEquals(listOf<ClubEvent>(ClubEvent.MessageSaid), alice.takeEvents())
        assertEquals(listOf<ClubEvent>(ClubEvent.Said(alice.profile, "hi")), bob.takeEvents())
    }

    @Test
    fun `a rename is the answer to the person and news to the others`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        changeNick(alice, "carol")
        val carol = Profile(nick("carol"), alice.profile.color)
        assertEquals(listOf<ClubEvent>(ClubEvent.Renamed(nick("alice"), alice.fingerprint, carol)), alice.takeEvents())
        assertEquals(listOf<ClubEvent>(ClubEvent.NickChanged(nick("alice"), alice.fingerprint, carol)), bob.takeEvents())
    }

    @Test
    fun `nobody can take someone else's nick and the one who asked is told with the nick they keep`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        changeNick(alice, "BOB")
        assertEquals("alice", alice.profile.nick.toString())
        assertEquals(listOf<ClubEvent>(ClubEvent.NickRefused(nick("alice"), nick("BOB"), NickRefusal.Taken)), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a person can change the case of their own nick`() {
        val alice = joined("alice")
        changeNick(alice, "Alice")
        assertEquals("Alice", alice.profile.nick.toString())
    }

    @Test
    fun `the same nick is no change and the person is told so while nobody else hears of it`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        changeNick(alice, "alice")
        assertEquals("alice", alice.profile.nick.toString())
        assertEquals(listOf<ClubEvent>(ClubEvent.NickRefused(nick("alice"), nick("alice"), NickRefusal.Unchanged)), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `the color the command brings is set and told to the person while nobody else hears of it`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents() // bob's join
        changeColor(alice, NickColor.GREEN)
        assertEquals(NickColor.GREEN, alice.profile.color)
        assertEquals(listOf<ClubEvent>(ClubEvent.ColorChanged(Profile(nick("alice"), NickColor.GREEN))), alice.takeEvents())
        assertTrue(bob.takeEvents().isEmpty())
    }

    @Test
    fun `a message after a new color shows the new color`() {
        val alice = joined("alice")
        val bob = joined("bob")
        changeColor(alice, NickColor.PINK)
        say(alice, "hi")
        assertEquals(listOf<ClubEvent>(ClubEvent.Said(Profile(nick("alice"), NickColor.PINK), "hi")), bob.takeEvents())
    }

    @Test
    fun `leaving is announced once and frees the nick`() {
        val alice = joined("alice")
        val bob = joined("bob")
        leave(alice)
        leave(alice)
        assertEquals(1, bob.takeEvents().count { it is ClubEvent.Left })
        assertEquals("alice", join("alice", presence("new"), fingerprint("new")).profile.nick.toString())
    }

    @Test
    fun `a person who left can come in again`() {
        val old = joined("alice")
        leave(old)
        assertEquals(listOf<ClubEvent>(ClubEvent.Welcome(Profile(nick("alice"), NickColor.RED))), tryJoin("alice").takeEvents())
    }

    @Test
    fun `a newcomer gets the color the join brings`() {
        club.apply(ClubCommand.Join(presence("alice"), fingerprint("alice"), nick("alice"), NickColor.CYAN))
        assertEquals(listOf<ClubEvent>(ClubEvent.Welcome(Profile(nick("alice"), NickColor.CYAN))), club.takeEvents().getValue(presence("alice")))
    }

    @Test
    fun `commands about someone not in the club change nothing`() {
        val bob = joined("bob")
        for (command in listOf(
            ClubCommand.Say(presence("ghost"), "hi"),
            ClubCommand.ChangeNick(presence("ghost"), nick("bob")),
            ClubCommand.ChangeColor(presence("ghost"), NickColor.RED),
            ClubCommand.LeaveClub(presence("ghost")),
        )) club.apply(command)
        assertTrue(bob.takeEvents().isEmpty())
        assertTrue(club.takeEvents().isEmpty(), "told nobody, the one who is not there included")
    }

    @Test
    fun `the same commands give the same state on two clubs`() {
        val clubs = List(2) { Club() }
        val commands = listOf(
            ClubCommand.Join(presence("alice"), fingerprint("alice"), nick("alice"), NickColor.RED),
            ClubCommand.Join(presence("bob"), fingerprint("bob"), nick("bob"), NickColor.BLUE),
            ClubCommand.Say(presence("alice"), "hi"),
            ClubCommand.ChangeNick(presence("bob"), nick("carol")),
            ClubCommand.ChangeColor(presence("alice"), NickColor.GREEN),
            ClubCommand.LeaveClub(presence("bob")),
        )
        val events = clubs.map { club -> commands.map { club.apply(it); club.takeEvents() } }
        assertEquals(events[0], events[1])
    }

    @Test
    fun `events are taken once by the key of the user they are for in the order their first came`() {
        join("alice")
        join("bob")
        val taken = club.takeEvents()
        assertEquals(listOf(presence("alice"), presence("bob")), taken.keys.toList())
        assertEquals(2, taken.getValue(presence("alice")).size, "the welcome and bob's join")
        assertTrue(club.takeEvents().isEmpty(), "taken again")
    }

    @Test
    fun `someone who has left is given nothing more`() {
        val alice = joined("alice")
        val bob = joined("bob")
        say(bob, "hi")
        leave(alice)
        assertEquals(listOf(presence("bob")), club.takeEvents().keys.toList())
    }

    @Test
    fun `a busy room loses nothing`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeEvents()
        repeat(100) { say(bob, "m$it") }
        val events = alice.takeEvents()
        assertEquals(100, events.size)
        assertEquals(ClubEvent.Said(bob.profile, "m99"), events.last())
    }

    @Test
    fun `a past event keeps the name it happened under`() {
        val alice = joined("alice")
        val bob = joined("bob")
        val before = alice.profile
        alice.takeEvents()
        say(alice, "before")
        changeNick(alice, "carol")
        assertEquals(ClubEvent.Said(before, "before"), bob.takeEvents().first())
    }
}
