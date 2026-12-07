package io.github.dandidev.sshc.load.fault

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class FaultEventTest {
    @Test
    fun `an event is written as a line and read back`() {
        val started = FaultEvent(12_345.milliseconds, FaultEventKind.STARTED, 2, pid = 4711)
        val killed = FaultEvent(13_000.milliseconds, FaultEventKind.KILLED, 2)
        assertEquals("""{"at":12345,"event":"started","node":2,"pid":4711}""", started.toLine())
        assertEquals(started, faultEventOrNull(started.toLine()))
        assertEquals(killed, faultEventOrNull(killed.toLine()))
    }

    @Test
    fun `a line that is no event is none`() {
        assertNull(faultEventOrNull(""))
        assertNull(faultEventOrNull("""{"at":1,"event":"melted","node":2,"pid":null}"""))
        assertNull(faultEventOrNull("""{"at":1,"event":"killed","node":2"""))
    }

    @Test
    fun `the monotonic clock goes on`() {
        val first = monotonicNow()
        assertTrue(monotonicNow() >= first && first.isPositive())
    }
}
