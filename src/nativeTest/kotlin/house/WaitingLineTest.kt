package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.NODE
import io.github.dandidev.sshc.RUN
import io.github.dandidev.sshc.DelayedClub
import io.github.dandidev.sshc.FakeClient
import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.takeLogged
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val LOST = "* lost contact with the club, please connect again"

/** A typed line the club doesn't answer at once, in the house. */
class WaitingLineTest {
    private var now = Duration.ZERO
    private val ssh = FakeSshServer()
    private val club = DelayedClub()
    private val house = Clubhouse(ssh, club, FloodGuard(clock = { now }), clock = { now }, node = NODE, run = RUN)

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    private fun joined(name: String): FakeClient = ssh.client(name).also {
        house.handle(it.connected)
        answer()
        it.takeSentText()
    }

    private fun answer() {
        club.answer()
        house.deliver()
    }

    private fun after(time: Duration) {
        now = time
        house.deliver()
    }

    @Test
    fun `a line answered in time shows nothing of the waiting`() {
        val alice = joined("alice")
        house.handle(alice.sends("hello\r"))
        alice.takeSentText()
        after(WAITING_TOLD_AFTER - 1.milliseconds)
        answer()
        after(GIVEN_UP_AFTER)
        assertEquals("", alice.takeSentText())
        assertFalse(alice.isClosed)
    }

    @Test
    fun `a line that waits is told so once and then told sent`() {
        val alice = joined("alice")
        house.handle(alice.sends("hello\r"))
        alice.takeSentText()
        assertEquals(WAITING_TOLD_AFTER, house.timeUntilDue())
        after(WAITING_TOLD_AFTER)
        assertTrue("* waiting: hello" in alice.takeSentText())
        after(WAITING_TOLD_AFTER * 2)
        assertEquals("", alice.takeSentText())
        answer()
        assertTrue("* sent: hello" in alice.takeSentText())
        assertEquals(Duration.INFINITE, house.timeUntilDue())
    }

    @Test
    fun `a late answer to a wish for a nick is shown after the sent line and logged`() {
        val alice = joined("alice")
        house.handle(alice.sends("/nick carol\r"))
        after(WAITING_TOLD_AFTER)
        takeLogged()
        alice.takeSentText()
        answer()
        val shown = alice.takeSentText()
        assertTrue(shown.indexOf("* sent: /nick carol") in 0..<shown.indexOf("is now"), shown)
        assertTrue(takeLogged().single().endsWith("nick changed to 'carol'"))
    }

    @Test
    fun `a line without an answer drops everyone with the reason`() {
        val alice = joined("alice")
        val bob = joined("bob")
        alice.takeSentText()
        house.handle(alice.sends("hello\r"))
        after(WAITING_TOLD_AFTER)
        alice.takeSentText()
        takeLogged()
        after(GIVEN_UP_AFTER)
        val writer = alice.takeSentText()
        assertTrue(writer.indexOf("* not confirmed: hello") in 0..<writer.indexOf(LOST), writer)
        val reader = bob.takeSentText()
        assertTrue(LOST in reader, reader)
        assertFalse("not confirmed" in reader, reader)
        assertTrue(alice.isClosed && bob.isClosed)
        val logged = takeLogged()
        assertEquals(2, logged.count { it.endsWith("dropped, no answer from the club") }, "$logged")
    }
}
