package io.github.dandidev.sshc.chat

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
    fun `allows ordinary connection`() = assertTrue(admission.tryAdmit("a", 0, 0, Duration.ZERO))

    @Test
    fun `refuses when server is full`() = assertFalse(admission.tryAdmit("a", 256, 0, Duration.ZERO))

    @Test
    fun `refuses when ip has too many`() = assertFalse(admission.tryAdmit("a", 16, 16, Duration.ZERO))

    @Test
    fun `limits attempt rate and recovers`() {
        val allowed = (1..40).count { admission.tryAdmit("a", 0, 0, Duration.ZERO) }
        assertEquals(CONNECT_BURST, allowed)
        assertTrue(admission.tryAdmit("b", 0, 0, Duration.ZERO))
        assertFalse(admission.tryAdmit("a", 0, 0, 1.seconds))
        assertTrue(admission.tryAdmit("a", 0, 0, 6.seconds))
    }
}
