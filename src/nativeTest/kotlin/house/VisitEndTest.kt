package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.FakeClient
import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.RecordingClub
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.showEvents
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.takeLogged
import io.github.dandidev.sshc.INPUT_OVERFLOW_NOTICE
import io.github.dandidev.sshc.SHUTDOWN_NOTICE
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.visitlog.DropReason
import io.github.dandidev.sshc.visitlog.LeaveReason
import io.github.dandidev.sshc.visitlog.VisitLog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/** What ends a visit, and what its end does, over a fake client and a real club. */
class VisitEndTest {
    private val ssh = FakeSshServer()
    private val club = RecordingClub()
    private val client = ssh.client("alice")

    // Another person in the club, to see what reaches it.
    private val bob = join("bob").also { club.takeEvents(it.id.presence()) }

    // Returns the client of the person who came in.
    private fun join(username: String, client: FakeClient = ssh.client(username)): FakeClient {
        club.apply(ClubCommand.Join(client.id.presence(), fingerprint(username), nick(username), NickColor.RED))
        return client
    }

    private fun connect(): Visit {
        join("alice", client)
        return Visit(
            client.id, VisitLog(client.clientAddress, fingerprint("alice")),
            ssh, Badge(client.id.presence(), fingerprint("alice"), Profile("alice", NickColor.RED)), club.mailroom, FloodGuard(clock = { Duration.ZERO }), pickColor = { NickColor.RED },
        )
    }

    // The messages bob was shown since the last call.
    private fun bobHeard(): List<String> = club.takeEvents(bob.id.presence()).filterIsInstance<ClubEvent.Said>().map { it.text }

    @Test
    fun `what the client sent reaches the club and does not end the visit`() {
        val visit = connect()
        assertNull(visit.handle(client.sends("hello\r")))
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `what the client sent before its end of input still counts and the end is a quit`() {
        val visit = connect()
        assertEquals(LeaveReason.Quit, visit.handle(client.sends("hello\r", isEndOfInput = true)))
        assertEquals(listOf("hello"), bobHeard())
    }

    @Test
    fun `the club's output is sent`() {
        val visit = connect()
        visit.showEvents(club)
        assertTrue("Welcome" in client.takeSentText())
    }

    @Test
    fun `a quit ends the visit and what comes after it in the same input is ignored`() {
        val visit = connect()
        assertEquals(LeaveReason.Quit, visit.handle(client.sends("/quit\rlate\r")))
        assertEquals(emptyList(), bobHeard())
    }

    @Test
    fun `the end of input is a quit`() {
        val visit = connect()
        assertEquals(LeaveReason.Quit, visit.handle(client.endsInput()))
    }

    @Test
    fun `a client that leaves too much output unread is dropped for not reading`() {
        val visit = connect()
        assertEquals(LeaveReason.Dropped(DropReason.NOT_READING), visit.handle(client.overflows(Buffer.OUTPUT)))
    }

    @Test
    fun `input over the limit drops the client and tells it why`() {
        val visit = connect()
        assertEquals(LeaveReason.Dropped(DropReason.INPUT_OVERFLOW), visit.handle(client.overflows(Buffer.INPUT)))
        val sent = client.takeSentText()
        assertEquals(1, sent.split(INPUT_OVERFLOW_NOTICE).size - 1, sent)
    }

    @Test
    fun `a lost connection ends the visit with libssh's explanation`() {
        val visit = connect()
        assertEquals(LeaveReason.Lost("gone"), visit.handle(client.ends("gone")))
    }

    @Test
    fun `an end has the person leave the club and logs why`() {
        val visit = connect()
        takeLogged()
        visit.end(LeaveReason.Quit)
        assertEquals(listOf(ClubCommand.LeaveClub(visit.presence)), club.applied.filterIsInstance<ClubCommand.LeaveClub>())
        assertEquals(listOf("INFO 203.0.113.7:50001 SHA256:alice 'alice' leave quit"), takeLogged())
    }

    @Test
    fun `ending after a quit tells the client exit status 0`() {
        val visit = connect()
        visit.end(LeaveReason.Quit)
        assertTrue(client.isClosed)
        assertEquals(0, client.closeStatus)
    }

    @Test
    fun `ending a drop closes the client without an exit status`() {
        val visit = connect()
        visit.end(LeaveReason.Dropped(DropReason.NOT_READING))
        assertTrue(client.isClosed)
        assertNull(client.closeStatus)
    }

    @Test
    fun `only a shutdown is told to the person as it ends the visit`() {
        val visit = connect()
        client.takeSentText()
        visit.end(LeaveReason.Quit)
        assertEquals("", client.takeSentText())
    }

    @Test
    fun `a shutdown tells the person on a line of its own and closes the client`() {
        val visit = connect()
        client.takeSentText()
        visit.end(LeaveReason.Shutdown)
        assertEquals("\r\n$SHUTDOWN_NOTICE\r\n", client.takeSentText())
        assertTrue(client.isClosed)
    }
}
