package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Which timing each reactor mode gives the event loop. */
class ReactorModeTest {
    @Test
    fun `the scheduled mode waits without a limit and asks for no check`() {
        val timing = timingFor(ReactorMode.SCHEDULED) { 10.seconds }
        assertEquals(WAIT_WITHOUT_LIMIT, timing.timeoutMs(10.seconds))
        assertFalse(timing.isCheckDue(1000.seconds))
    }

    @Test
    fun `the polling mode counts its interval from the time it was made`() {
        val timing = timingFor(ReactorMode.POLLING) { 10.seconds }
        assertEquals(CHECK_INTERVAL.inWholeMilliseconds.toInt(), timing.timeoutMs(10.seconds))
        assertFalse(timing.isCheckDue(10.seconds + CHECK_INTERVAL - 1.milliseconds))
        assertTrue(timing.isCheckDue(10.seconds + CHECK_INTERVAL))
    }

    @Test
    fun `every mode gives a timing`() {
        ReactorMode.entries.forEach { timingFor(it) { 0.seconds } }
    }
}
