package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Which connections may start, and how the rate limit recovers. */
class AdmissionTest {
    private val admission = Admission()

    @Test
    fun allowsOrdinaryConnection() = assertTrue(admission.allows("a", 0, 0, Duration.ZERO))

    @Test
    fun refusesWhenServerIsFull() = assertFalse(admission.allows("a", 256, 0, Duration.ZERO))

    @Test
    fun refusesWhenIpHasTooMany() = assertFalse(admission.allows("a", 16, 16, Duration.ZERO))

    @Test
    fun limitsAttemptRateAndRecovers() {
        val allowed = (1..40).count { admission.allows("a", 0, 0, Duration.ZERO) }
        assertEquals(CONNECT_BURST, allowed)
        assertTrue(admission.allows("b", 0, 0, Duration.ZERO))
        assertFalse(admission.allows("a", 0, 0, 1.seconds))
        assertTrue(admission.allows("a", 0, 0, 6.seconds))
    }
}
