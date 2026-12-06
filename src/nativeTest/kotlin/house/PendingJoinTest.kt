package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.NODE
import io.github.dandidev.sshc.RUN
import io.github.dandidev.sshc.DelayedClub
import io.github.dandidev.sshc.FakeClient
import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.INPUT_OVERFLOW_NOTICE
import io.github.dandidev.sshc.SHUTDOWN_NOTICE
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.takeLogged
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val WAITING = "* waiting to join\r\n"
private const val GIVEN_UP = "* could not join, try again later\r\n"

/** Someone whose join the club doesn't answer at once. */
class PendingJoinTest {
    private var now = Duration.ZERO
    private val ssh = FakeSshServer()
    private val club = DelayedClub()
    private val house = Clubhouse(ssh, club, FloodGuard(clock = { now }), clock = { now }, node = NODE, run = RUN)

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    private fun connect(): FakeClient = ssh.client("alice").also { house.handle(it.connected) }

    private fun after(time: Duration) {
        now = time
        house.deliver()
    }

    private fun answer() {
        club.answer()
        house.deliver()
    }

    private fun leaves() = club.given.filterIsInstance<ClubCommand.LeaveClub>().size

    @Test
    fun `they are told that they wait only after a while and only once and then welcomed`() {
        val alice = connect()
        after(WAITING_TOLD_AFTER - 1.milliseconds)
        assertEquals("", alice.takeSentText())
        after(WAITING_TOLD_AFTER)
        assertEquals(WAITING, alice.takeSentText())
        after(WAITING_TOLD_AFTER * 2)
        assertEquals("", alice.takeSentText())
        answer()
        assertTrue("Welcome, " in alice.takeSentText())
        after(GIVEN_UP_AFTER)
        assertFalse(alice.isClosed, "given up although welcomed")
    }

    @Test
    fun `a join without an answer is given up and the club is told of the leave`() {
        val alice = connect()
        after(GIVEN_UP_AFTER)
        assertEquals(GIVEN_UP, alice.takeSentText())
        assertEquals(1, alice.closeStatus)
        assertEquals(1, leaves())
        assertTrue(takeLogged().single().endsWith("refused, username 'alice': no answer from the club"))
        answer()
        assertEquals("", alice.takeSentText())
    }

    @Test
    fun `what they type while waiting never reaches the club`() {
        val alice = connect()
        house.handle(alice.sends("hello\r"))
        answer()
        house.handle(alice.sends("later\r"))
        assertEquals(listOf("later"), club.given.filterIsInstance<ClubCommand.Say>().map { it.text })
    }

    @Test
    fun `someone who goes while waiting leaves the club too`() {
        val goings = listOf<Pair<String, (FakeClient) -> Unit>>(
            "end of input" to { house.handle(it.endsInput()) },
            "too much waiting to be handled" to { house.handle(it.overflows(Buffer.INPUT)) },
            "connection lost" to { house.handle(it.ends()) },
        )
        for ((why, go) in goings) {
            val before = leaves()
            val alice = connect()
            go(alice)
            assertTrue(alice.isClosed, why)
            assertEquals(before + 1, leaves(), why)
            assertTrue(takeLogged().single().endsWith("abandoned, username 'alice': $why"), why)
            answer()
        }
    }

    @Test
    fun `only a full input is told to someone who goes while waiting`() {
        val alice = connect()
        house.handle(alice.overflows(Buffer.INPUT))
        assertTrue(INPUT_OVERFLOW_NOTICE in alice.takeSentText())
        answer()
        val bob = ssh.client("bob").also { house.handle(it.connected) }
        house.handle(bob.overflows(Buffer.OUTPUT))
        assertEquals("", bob.takeSentText())
    }

    @Test
    fun `a refusal that comes late is told and closes`() {
        val first = connect()
        answer()
        val again = connect()
        answer()
        assertEquals(1, again.closeStatus)
        assertFalse(first.isClosed)
    }

    @Test
    fun `at the shutdown those who wait are told`() {
        val alice = connect()
        house.close()
        assertTrue(SHUTDOWN_NOTICE in alice.takeSentText())
        assertTrue(alice.isClosed)
        assertEquals(1, leaves())
    }

    @Test
    fun `the house is due when the next one has waited long enough`() {
        assertEquals(Duration.INFINITE, house.timeUntilDue())
        connect()
        assertEquals(WAITING_TOLD_AFTER, house.timeUntilDue())
        after(WAITING_TOLD_AFTER)
        assertEquals(GIVEN_UP_AFTER - WAITING_TOLD_AFTER, house.timeUntilDue())
        answer()
        assertEquals(Duration.INFINITE, house.timeUntilDue())
    }
}
