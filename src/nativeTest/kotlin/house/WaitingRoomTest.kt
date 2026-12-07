package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.FakeClient
import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.NODE
import io.github.dandidev.sshc.RUN
import io.github.dandidev.sshc.RecordingClub
import io.github.dandidev.sshc.SHUTDOWN_NOTICE
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.username
import io.github.dandidev.sshc.visitlog.VisitLog
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** The guests whose join the club hasn't answered. */
class WaitingRoomTest {
    private var now = Duration.ZERO
    private val ssh = FakeSshServer()
    private val club = RecordingClub()
    private val room = WaitingRoom(ssh, club.mailroom) { now }
    private val alice: FakeClient = ssh.client("alice")
    private val presence = alice.id.presence(NODE, RUN)

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
        room.wait(presence, Guest(alice.id, fingerprint("alice"), username("alice"), nick("alice"), VisitLog("a", fingerprint("alice"))))
    }

    private fun leaves() = club.applied.filterIsInstance<ClubCommand.LeaveClub>().size

    @Test
    fun `a guest is due to be told and then to be given up and leaves when taken`() {
        assertEquals(WAITING_TOLD_AFTER, room.dueAt())
        now = WAITING_TOLD_AFTER
        room.seeToWaiting()
        assertTrue("* waiting to join" in alice.takeSentText())
        assertEquals(GIVEN_UP_AFTER, room.dueAt())
        assertEquals(alice.id, room.takeOrNull(presence)?.id)
        assertNull(room.takeOrNull(presence))
        assertNull(room.dueAt())
    }

    @Test
    fun `a join given up is told and closed and the club is told of the leave`() {
        now = GIVEN_UP_AFTER
        room.seeToWaiting()
        assertTrue("* could not join" in alice.takeSentText())
        assertTrue(alice.isClosed)
        assertEquals(1, leaves())
        assertNull(room.dueAt())
    }

    // A second guest, bob, who waits as alice does.
    private fun bobWaits(): FakeClient {
        val bob = ssh.client("bob")
        room.wait(bob.id.presence(NODE, RUN), Guest(bob.id, fingerprint("bob"), username("bob"), nick("bob"), VisitLog("b", fingerprint("bob"))))
        return bob
    }

    @Test
    fun `two joins given up in the same round are both told and closed`() {
        val bob = bobWaits()
        now = GIVEN_UP_AFTER
        room.seeToWaiting()
        assertTrue(alice.isClosed && bob.isClosed)
        assertEquals(2, leaves())
        assertNull(room.dueAt())
    }

    @Test
    fun `an event of someone who is not waiting is not handled`() {
        assertFalse(room.tryHandle(ssh.client("bob").id.presence(NODE, RUN), alice.ends()))
        assertTrue(room.tryHandle(presence, alice.sends("hello\r")))
        assertFalse(alice.isClosed)
        assertEquals(0, leaves())
    }

    @Test
    fun `a guest who goes while waiting is closed and leaves the club too`() {
        assertTrue(room.tryHandle(presence, alice.ends()))
        assertTrue(alice.isClosed)
        assertEquals(1, leaves())
        assertTrue(takeLogged().single().endsWith("abandoned, username 'alice': connection lost"))
    }

    @Test
    fun `at the shutdown every guest who waits is told and closed`() {
        val bob = bobWaits()
        room.shutDown()
        assertTrue(alice.isClosed && bob.isClosed)
        assertEquals(2, leaves())
    }

    @Test
    fun `at the shutdown a guest who waits is told and closed`() {
        room.shutDown()
        assertTrue(SHUTDOWN_NOTICE in alice.takeSentText())
        assertTrue(alice.isClosed)
        assertEquals(1, leaves())
        assertNull(room.dueAt())
    }
}
