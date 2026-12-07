package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.client.ClientEvent
import io.github.dandidev.sshc.load.client.FailureKind
import io.github.dandidev.sshc.load.client.LeaveCause
import io.github.dandidev.sshc.load.fault.NodeVisit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RunTallyTest {
    private val tally = RunTally()

    @Test
    fun `a bot that comes back is one bot joined and two visits at its last join`() {
        tally.record(3, ClientEvent.Joined("bot-3"), 10.seconds)
        tally.record(3, ClientEvent.Left("bot-3", LeaveCause.QUIT), 20.seconds)
        tally.record(3, ClientEvent.Joined("bot-3"), 50.seconds)
        assertEquals(1, tally.joined)
        assertEquals(2, tally.visits)
        assertEquals(mapOf(3 to 50.seconds), tally.joinTimes)
    }

    @Test
    fun `failed logins and lost connections are counted when they happen and the first of each is kept`() {
        tally.record(1, ClientEvent.Failed("bot-1", FailureKind.LOGIN, "refused"), 1.seconds)
        tally.record(2, ClientEvent.Failed("bot-2", FailureKind.WELCOME, "no welcome"), 2.seconds)
        tally.record(4, ClientEvent.Left("bot-4", LeaveCause.LOST), 12.seconds)
        tally.record(5, ClientEvent.Failed("bot-5", FailureKind.QUIT, "still open"), 13.seconds)
        assertEquals(listOf(2, 2), listOf(tally.failedLogins, tally.lostConnections))
        assertEquals("refused", tally.firstLoginFailure)
        assertEquals("bot-4 at 12 s: it ended by itself", tally.firstLostConnection)
        tally.record(4, ClientEvent.Failed("bot-4", FailureKind.LOST, "no login after it"), 40.seconds)
        assertEquals(listOf(3, 2), listOf(tally.failedLogins, tally.lostConnections), "a bot that could not come back is a failed login")
    }

    @Test
    fun `each visit is kept with its node and ends when the bot leaves and a lost one says so`() {
        tally.record(3, ClientEvent.Joined("bot-3"), 10.seconds, node = 1)
        tally.record(3, ClientEvent.Left("bot-3", LeaveCause.LOST), 20.seconds, node = 1)
        tally.record(3, ClientEvent.Joined("bot-3"), 22.seconds, node = 2)
        assertEquals(
            listOf(NodeVisit(3, 1, 10.seconds, until = 20.seconds, isLost = true), NodeVisit(3, 2, 22.seconds)),
            tally.visitsOnNodes,
        )
    }

    @Test
    fun `nothing failed is no failure named`() {
        assertNull(tally.firstLoginFailure)
        assertNull(tally.firstLostConnection)
    }

    @Test
    fun `the last minute holds the messages and latencies of sixty seconds and forgets the older ones`() {
        tally.record(1, ClientEvent.Said("bot-1", "a"), 0.seconds)
        tally.recordLatency(100.milliseconds)
        repeat(59) { tally.endSecond() }
        tally.record(1, ClientEvent.Said("bot-1", "b"), 59.seconds)
        tally.recordLatency(10.milliseconds)
        assertEquals(2, tally.sentInLastMinute())
        assertEquals(2L, tally.lastMinuteLatency().count)
        tally.endSecond()
        assertEquals(1, tally.sentInLastMinute(), "the first second is a minute old")
        assertEquals(1L, tally.lastMinuteLatency().count)
        assertEquals(2L, tally.latency().count, "the whole run keeps both")
    }
}
